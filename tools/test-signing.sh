#!/usr/bin/env bash
# Exercise actual PKCS12 provisioning and fail-closed publication wiring.
# Tests both mocked apksigner formats (legacy and Build-Tools 37+) and real apksigner when present.
set -euo pipefail
cd "$(dirname "$0")/.."
temp=$(mktemp -d)
trap 'rm -rf -- "$temp"' EXIT
mkdir -p "$temp/bin" "$temp/build/debug" "$temp/sdk"

cat > "$temp/bin/gh" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
case "$1 $2" in
  'auth status') exit 0 ;;
  'api repos/stdinin/MeloSnow/actions/variables') cat "$MOCK_HOME/pin" 2>/dev/null || : ;;
  'variable set') printf %s "${@: -1}" > "$MOCK_HOME/pin" ;;
  'secret set') cat > "$MOCK_HOME/$3" ;;
  *) exit 1 ;;
esac
MOCK

cat > "$temp/sdk/apksigner" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
case $1 in
  verify)
    case "${MOCK_APKSIGNER_FORMAT:-legacy}" in
      legacy)
        echo "Signer #1 certificate DN: CN=MeloSnow, O=Personal Development"
        echo "Signer #1 certificate SHA-256 digest: $MOCK_CERT"
        ;;
      v2_37)
        echo "V2 Signer: certificate DN: C=US, O=Android, CN=Android Debug"
        echo "V2 Signer: certificate SHA-256 digest: $MOCK_CERT"
        echo "V2 Signer: public key SHA-256 digest: $(printf '%064d' 9)"
        ;;
      v3_37)
        echo "V3.0 Signer: certificate DN: CN=MeloSnow, O=Personal Development"
        echo "V3.0 Signer: certificate SHA-256 digest: $MOCK_CERT"
        echo "V3.0 Signer: public key SHA-256 digest: $(printf '%064d' 9)"
        echo "Source Stamp Signer: certificate SHA-256 digest: $(printf '%064d' 8)"
        ;;
      multi)
        echo "Signer #1 certificate SHA-256 digest: $MOCK_CERT"
        echo "Signer #2 certificate SHA-256 digest: $(printf '%064d' 7)"
        ;;
      *) exit 1 ;;
    esac
    ;;
  sign)
    while [[ $1 != --out ]]; do shift; done
    cp -- "$3" "$2"
    ;;
  *) exit 1 ;;
esac
MOCK

cat > "$temp/sdk/aapt" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
if [[ $1 == dump && $2 == badging ]]; then
  echo "package: name='${MOCK_APP_ID:-io.github.stdinin.melosnow.dev}' versionCode='149' versionName='0.8.1' platformBuildVersionName='17'"
else
  exit 1
fi
MOCK

chmod +x "$temp"/bin/gh "$temp"/sdk/apksigner "$temp"/sdk/aapt
export PATH="$temp/bin:$PATH" MOCK_HOME="$temp" MELOSNOW_SIGNING_DIR="$temp/key"

# 1. Provision PKCS12 keystore idempotently
bash tools/setup-signing.sh
[[ -s $temp/key/melosnow.p12 && -s $temp/MELOSNOW_SIGNING_KEYSTORE_B64 && -s $temp/MELOSNOW_SIGNING_PASSWORD ]]
[[ $(wc -c < "$temp/MELOSNOW_SIGNING_PASSWORD") == 64 ]]
original=$(sha256sum "$temp/key/melosnow.p12")
bash tools/setup-signing.sh
[[ $original == "$(sha256sum "$temp/key/melosnow.p12")" ]]

# Create valid minimal ZIP fixtures as APKs
python3 - "$temp/build/debug/app-arm64-v8a-debug.apk" "$temp/build/debug/app-armeabi-v7a-debug.apk" "$temp/build/debug/app-universal-debug.apk" <<'PY'
import sys, zipfile
for path in sys.argv[1:]:
    with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("AndroidManifest.xml", b"fixture-manifest")
        zf.writestr("classes.dex", b"fixture-dex")
PY

export MOCK_CERT=$(cat "$temp/pin")

# 2. Preview mode with Build-Tools 37 V2 format and publish filter
unset MELOSNOW_SIGNING_KEYSTORE_B64 MELOSNOW_SIGNING_PASSWORD MELOSNOW_SIGNER_SHA256
MOCK_APKSIGNER_FORMAT=v2_37 MELOSNOW_EXPECTED_APPLICATION_ID=io.github.stdinin.melosnow.dev \
  MELOSNOW_PUBLISH_FILTER='(arm64-v8a|universal)' \
  bash tools/publish-debug-apks.sh "$temp/build/debug" "$temp/sdk"
grep -q '^mode=preview$' "$temp/build/published/signing-report.txt"
grep -q '^signing_mode=preview$' "$temp/build/published/BUILD-INFO.txt"
grep -q 'applicationId=io.github.stdinin.melosnow.dev' "$temp/build/published/BUILD-INFO.txt"
[[ ! -e "$temp/build/published/app-armeabi-v7a-debug.apk" ]]
! grep -q 'armeabi-v7a' "$temp/build/published/SHA256SUMS"
(cd "$temp/build/published" && sha256sum -c SHA256SUMS >/dev/null)
rm -rf "$temp/build/published"

# 3. Persistent mode with Build-Tools 37 V3.0 format + Source Stamp + public key lines
export MELOSNOW_SIGNING_KEYSTORE_B64=$(cat "$temp/MELOSNOW_SIGNING_KEYSTORE_B64")
export MELOSNOW_SIGNING_PASSWORD=$(cat "$temp/MELOSNOW_SIGNING_PASSWORD")
export MELOSNOW_SIGNER_SHA256="$MOCK_CERT"
MOCK_APKSIGNER_FORMAT=v3_37 MELOSNOW_EXPECTED_APPLICATION_ID=io.github.stdinin.melosnow.dev \
  bash tools/publish-debug-apks.sh "$temp/build/debug" "$temp/sdk"
grep -q '^mode=persistent$' "$temp/build/published/signing-report.txt"
grep -q '^app-arm64-v8a-debug.apk ' "$temp/build/published/signing-report.txt"
grep -q '^app-universal-debug.apk ' "$temp/build/published/signing-report.txt"
(cd "$temp/build/published" && sha256sum -c SHA256SUMS >/dev/null)
rm -rf "$temp/build/published"

# 4. Persistent mode with legacy Signer #1 format
MOCK_APKSIGNER_FORMAT=legacy bash tools/publish-debug-apks.sh "$temp/build/debug" "$temp/sdk"
grep -q '^mode=persistent$' "$temp/build/published/signing-report.txt"
rm -rf "$temp/build/published"

# 5. Fail closed on multiple signers
if MOCK_APKSIGNER_FORMAT=multi bash tools/publish-debug-apks.sh "$temp/build/debug" "$temp/sdk" 2>/dev/null; then exit 1; fi
[[ ! -e $temp/build/published ]]

# 6. Fail closed on unexpected applicationId
if MELOSNOW_EXPECTED_APPLICATION_ID=com.wrong.pkg bash tools/publish-debug-apks.sh "$temp/build/debug" "$temp/sdk" 2>/dev/null; then exit 1; fi
[[ ! -e $temp/build/published ]]

# 7. Fail closed on fingerprint mismatch
export MELOSNOW_SIGNER_SHA256=$(printf '%064d' 0)
if bash tools/publish-debug-apks.sh "$temp/build/debug" "$temp/sdk" 2>/dev/null; then exit 1; fi
[[ ! -e $temp/build/published ]]

# 8. Fail closed on incomplete persistent config
unset MELOSNOW_SIGNING_KEYSTORE_B64
if bash tools/publish-debug-apks.sh "$temp/build/debug" "$temp/sdk" 2>/dev/null; then exit 1; fi
[[ ! -e $temp/build/published ]]

# 9. Fail closed on corrupt (non-ZIP) APK
printf 'not-a-zip' > "$temp/build/debug/app-corrupt-debug.apk"
unset MELOSNOW_SIGNER_SHA256 MELOSNOW_SIGNING_PASSWORD
if bash tools/publish-debug-apks.sh "$temp/build/debug" "$temp/sdk" 2>/dev/null; then exit 1; fi
[[ ! -e $temp/build/published ]]
rm -f "$temp/build/debug/app-corrupt-debug.apk"

# 10. Refuse to overwrite a differently pinned repo signer
printf '%064d' 0 > "$temp/pin"
if bash tools/setup-signing.sh 2>/dev/null; then exit 1; fi
[[ $original == "$(sha256sum "$temp/key/melosnow.p12")" ]]

# 11. Real apksigner sign+verify test when Android Build-Tools 37.0.0 is installed
real_bt="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}/build-tools/37.0.0"
if [[ -x "$real_bt/apksigner" ]]; then
  mkdir -p "$temp/real-bt"
  cat > "$temp/real-bt/apksigner" <<EOF
#!/usr/bin/env bash
set -euo pipefail
if [[ \$1 == sign || \$1 == verify ]]; then
  cmd=\$1
  shift
  exec "$real_bt/apksigner" "\$cmd" --min-sdk-version 24 "\$@"
fi
exec "$real_bt/apksigner" "\$@"
EOF
  chmod +x "$temp/real-bt/apksigner"
  export MELOSNOW_SIGNING_KEYSTORE_B64=$(cat "$temp/MELOSNOW_SIGNING_KEYSTORE_B64")
  export MELOSNOW_SIGNING_PASSWORD=$(cat "$temp/MELOSNOW_SIGNING_PASSWORD")
  export MELOSNOW_SIGNER_SHA256="$MOCK_CERT"
  bash tools/publish-debug-apks.sh "$temp/build/debug" "$temp/real-bt"
  grep -q "^app-arm64-v8a-debug.apk signer=${MOCK_CERT,,}$" "$temp/build/published/signing-report.txt"
  (cd "$temp/build/published" && sha256sum -c SHA256SUMS >/dev/null)
  rm -rf "$temp/build/published"
fi

# 12. Upgrade compatibility diagnostics (OK, package mismatch, signature mismatch, downgrade)
mkdir -p "$temp/compat-bt"
cat > "$temp/compat-bt/apksigner" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
target=${@: -1}
case "$(basename "$target")" in
  *preview*) cert=$(printf '%064d' 5) ;;
  *) cert=$MOCK_CERT ;;
esac
echo "Verifies"
echo "Verified using v2 scheme (APK Signature Scheme v2): true"
echo "Verified using v3 scheme (APK Signature Scheme v3): true"
echo "V3.0 Signer: certificate SHA-256 digest: $cert"
MOCK
cat > "$temp/compat-bt/aapt" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
target=${@: -1}
case "$(basename "$target")" in
  old-v153.apk) echo "package: name='io.github.stdinin.melosnow.dev' versionCode='153' versionName='0.8.1'" ;;
  new-v155.apk) echo "package: name='io.github.stdinin.melosnow.dev' versionCode='155' versionName='0.8.1'" ;;
  preview-v175.apk) echo "package: name='io.github.stdinin.melosnow.dev' versionCode='175' versionName='0.8.1'" ;;
  otherpkg-v155.apk) echo "package: name='io.github.stdinin.melosnow' versionCode='155' versionName='0.8.1'" ;;
  *) exit 1 ;;
esac
MOCK
chmod +x "$temp/compat-bt/apksigner" "$temp/compat-bt/aapt"
for f in old-v153.apk new-v155.apk preview-v175.apk otherpkg-v155.apk; do
  cp "$temp/build/debug/app-arm64-v8a-debug.apk" "$temp/build/$f"
done
export MELOSNOW_SIGNER_SHA256="$MOCK_CERT"
bash tools/verify-upgrade-compat.sh --inspect "$temp/build/new-v155.apk" "$temp/compat-bt" | grep -q '^signer_kind=persistent$'
bash tools/verify-upgrade-compat.sh "$temp/build/old-v153.apk" "$temp/build/new-v155.apk" "$temp/compat-bt" | grep -q '^verdict=OK_UPGRADE '
rc=0; bash tools/verify-upgrade-compat.sh "$temp/build/old-v153.apk" "$temp/build/otherpkg-v155.apk" "$temp/compat-bt" >/dev/null || rc=$?
[[ $rc == 10 ]]
rc=0; bash tools/verify-upgrade-compat.sh "$temp/build/old-v153.apk" "$temp/build/preview-v175.apk" "$temp/compat-bt" >/dev/null || rc=$?
[[ $rc == 11 ]]
rc=0; bash tools/verify-upgrade-compat.sh "$temp/build/new-v155.apk" "$temp/build/old-v153.apk" "$temp/compat-bt" >/dev/null || rc=$?
[[ $rc == 12 ]]

echo 'Signing configuration regression passed.'

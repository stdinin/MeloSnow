#!/usr/bin/env bash
# Exercise actual PKCS12 provisioning and fail-closed publication wiring.
# gh and apksigner are mocked; Android CI itself verifies real APKs with apksigner.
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
  verify) echo "Signer #1 certificate SHA-256 digest: $MOCK_CERT" ;;
  sign)
    while [[ $1 != --out ]]; do shift; done
    cp -- "$3" "$2"
    ;;
  *) exit 1 ;;
esac
MOCK
chmod +x "$temp"/bin/gh "$temp"/sdk/apksigner
export PATH="$temp/bin:$PATH" MOCK_HOME="$temp" MELOSNOW_SIGNING_DIR="$temp/key"
bash tools/setup-signing.sh
[[ -s $temp/key/melosnow.p12 && -s $temp/MELOSNOW_SIGNING_KEYSTORE_B64 && -s $temp/MELOSNOW_SIGNING_PASSWORD ]]
[[ $(wc -c < "$temp/MELOSNOW_SIGNING_PASSWORD") == 64 ]]
original=$(sha256sum "$temp/key/melosnow.p12")
bash tools/setup-signing.sh
[[ $original == "$(sha256sum "$temp/key/melosnow.p12")" ]]
printf fixture > "$temp/build/debug/app-arm64-v8a-debug.apk"
export MOCK_CERT=$(cat "$temp/pin")
unset MELOSNOW_SIGNING_KEYSTORE_B64 MELOSNOW_SIGNING_PASSWORD MELOSNOW_SIGNER_SHA256
bash tools/publish-debug-apks.sh "$temp/build/debug" "$temp/sdk"
grep -q '^mode=preview$' "$temp/build/published/signing-report.txt"
rm -rf "$temp/build/published"
export MELOSNOW_SIGNING_KEYSTORE_B64=$(cat "$temp/MELOSNOW_SIGNING_KEYSTORE_B64")
export MELOSNOW_SIGNING_PASSWORD=$(cat "$temp/MELOSNOW_SIGNING_PASSWORD")
export MELOSNOW_SIGNER_SHA256="$MOCK_CERT"
bash tools/publish-debug-apks.sh "$temp/build/debug" "$temp/sdk"
grep -q '^mode=persistent$' "$temp/build/published/signing-report.txt"
rm -rf "$temp/build/published"
export MELOSNOW_SIGNER_SHA256=$(printf '%064d' 0)
if bash tools/publish-debug-apks.sh "$temp/build/debug" "$temp/sdk"; then exit 1; fi
[[ ! -e $temp/build/published ]]
unset MELOSNOW_SIGNING_KEYSTORE_B64
if bash tools/publish-debug-apks.sh "$temp/build/debug" "$temp/sdk"; then exit 1; fi
[[ ! -e $temp/build/published ]]
printf '%064d' 0 > "$temp/pin"
if bash tools/setup-signing.sh; then exit 1; fi
[[ $original == "$(sha256sum "$temp/key/melosnow.p12")" ]]
echo 'Signing configuration regression passed.'

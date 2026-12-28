#!/usr/bin/env bash
# Never publish APKs unless every APK passes ZIP integrity, package metadata, and signature verification.
set -euo pipefail
umask 077
[[ $# == 2 ]] || { echo "usage: bash tools/publish-debug-apks.sh APK_DIRECTORY BUILD_TOOLS_DIRECTORY" >&2; exit 2; }
input=$(realpath "$1")
build_tools=$(realpath "$2")
apksigner="$build_tools/apksigner"
aapt="$build_tools/aapt"
[[ -x $apksigner ]] || { echo "apksigner missing: $apksigner" >&2; exit 1; }
output="$input/../published"
[[ ! -e $output ]] || { echo "Published directory already exists; rebuild first." >&2; exit 1; }
temp=$(mktemp -d "$input/../.publish.XXXXXXXX")
keydir=$(mktemp -d)
trap 'rm -rf -- "$temp" "$keydir"' EXIT

pin=${MELOSNOW_SIGNER_SHA256:-}
resign=${MELOSNOW_RESIGN:-true}
build_mode=${MELOSNOW_BUILD_MODE:-debug}
expected_app_id=${MELOSNOW_EXPECTED_APPLICATION_ID:-}
mode=preview

if [[ -n ${MELOSNOW_SIGNING_KEYSTORE_B64:-} || -n ${MELOSNOW_SIGNING_PASSWORD:-} || -n $pin ]]; then
    if [[ $resign == true ]]; then
        [[ -n ${MELOSNOW_SIGNING_KEYSTORE_B64:-} && -n ${MELOSNOW_SIGNING_PASSWORD:-} && $pin =~ ^[a-fA-F0-9]{64}$ ]] || {
            echo "Incomplete persistent signer configuration; no APK will be published." >&2; exit 1;
        }
        printf %s "$MELOSNOW_SIGNING_KEYSTORE_B64" | base64 --decode > "$keydir/melosnow.p12"
        unset MELOSNOW_SIGNING_KEYSTORE_B64
    else
        [[ $pin =~ ^[a-fA-F0-9]{64}$ ]] || {
            echo "Missing or invalid MELOSNOW_SIGNER_SHA256 for verify-only persistent publication." >&2; exit 1;
        }
    fi
    mode=persistent
fi

extract_cert_sha256s() {
    # Supports legacy apksigner ("Signer #1 certificate SHA-256 digest: ...")
    # and Android Build-Tools 37+ ("V2 Signer: certificate SHA-256 digest: ...",
    # "V3.0 Signer: certificate SHA-256 digest: ...", etc.), while excluding
    # Source Stamp signers and public-key digests.
    printf '%s\n' "$1" | sed -nE \
        's/^(Signer #[0-9]+|V[0-9]+(\.[0-9]+)?( Hybrid [A-Za-z]+)? Signer( #[0-9]+)?( \([^)]+\))?:) certificate SHA-256 digest: ([0-9a-fA-F]{64})[[:space:]]*$/\6/p'
}

shopt -s nullglob
raw_apks=("$input"/*.apk)
(( ${#raw_apks[@]} > 0 )) || { echo "No APK to publish in $input" >&2; exit 1; }
publish_filter=${MELOSNOW_PUBLISH_FILTER:-}
filtered_apks=()
for candidate in "${raw_apks[@]}"; do
    cname=${candidate##*/}
    if [[ -z $publish_filter || $cname =~ $publish_filter ]]; then
        filtered_apks+=("$candidate")
    fi
done
(( ${#filtered_apks[@]} > 0 )) || { echo "No APK matched MELOSNOW_PUBLISH_FILTER='$publish_filter' in $input" >&2; exit 1; }
mapfile -t apks < <(printf '%s\n' "${filtered_apks[@]}" | LC_ALL=C sort)

git_commit=${GITHUB_SHA:-$(git rev-parse HEAD 2>/dev/null || echo unknown)}
git_ref=${GITHUB_REF_NAME:-$(git rev-parse --abbrev-ref HEAD 2>/dev/null || echo unknown)}
ci_run_number=${GITHUB_RUN_NUMBER:-local}
ci_run_id=${GITHUB_RUN_ID:-local}
if [[ -n ${GITHUB_SERVER_URL:-} && -n ${GITHUB_REPOSITORY:-} && -n ${GITHUB_RUN_ID:-} ]]; then
    ci_run_url="${GITHUB_SERVER_URL}/${GITHUB_REPOSITORY}/actions/runs/${GITHUB_RUN_ID}"
else
    ci_run_url=local
fi

printf 'mode=%s\n' "$mode" > "$temp/signing-report.txt"
{
    printf 'project=MeloSnow\n'
    printf 'git_commit=%s\n' "$git_commit"
    printf 'git_ref=%s\n' "$git_ref"
    printf 'ci_run_number=%s\n' "$ci_run_number"
    printf 'ci_run_id=%s\n' "$ci_run_id"
    printf 'ci_run_url=%s\n' "$ci_run_url"
    printf 'build_mode=%s\n' "$build_mode"
    printf 'signing_mode=%s\n' "$mode"
    printf 'build_utc=%s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
} > "$temp/BUILD-INFO.txt"

recorded_signer=""
for apk in "${apks[@]}"; do
    name=${apk##*/}
    dest="$temp/$name"
    if [[ $mode == persistent && $resign == true ]]; then
        "$apksigner" sign --ks "$keydir/melosnow.p12" --ks-type PKCS12 --ks-key-alias melosnow \
            --ks-pass env:MELOSNOW_SIGNING_PASSWORD --key-pass env:MELOSNOW_SIGNING_PASSWORD \
            --v4-signing-enabled false --out "$dest" "$apk"
    else
        cp -- "$apk" "$dest"
    fi

    if ! python3 -m zipfile -t "$dest" >/dev/null 2>&1; then
        echo "APK ZIP integrity check failed for $name" >&2
        exit 1
    fi

    if ! verified=$("$apksigner" verify --print-certs "$dest" 2>&1); then
        echo "apksigner verify failed for $name:" >&2
        printf '%s\n' "$verified" >&2
        exit 1
    fi
    mapfile -t certs < <(extract_cert_sha256s "$verified")
    if [[ ${#certs[@]} != 1 || ! ${certs[0]:-} =~ ^[0-9a-fA-F]{64}$ ]]; then
        echo "Expected exactly one signing certificate for $name; apksigner output:" >&2
        printf '%s\n' "$verified" >&2
        exit 1
    fi
    signer=${certs[0],,}
    if [[ $mode == persistent && $signer != ${pin,,} ]]; then
        echo "Signer fingerprint mismatch for $name: got $signer, expected ${pin,,}; no APK will be published." >&2
        exit 1
    fi
    if [[ -n $recorded_signer && $recorded_signer != "$signer" ]]; then
        echo "Inconsistent signer across APKs in same build: $name has $signer vs $recorded_signer" >&2
        exit 1
    fi
    recorded_signer=$signer

    pkg_name="unknown"
    ver_code="unknown"
    ver_name="unknown"
    if [[ -x $aapt ]]; then
        if ! badging=$("$aapt" dump badging "$dest" 2>&1); then
            echo "aapt dump badging failed for $name:" >&2
            printf '%s\n' "$badging" >&2
            exit 1
        fi
        pkg_line=$(printf '%s\n' "$badging" | head -n 1)
        pkg_name=$(printf '%s\n' "$pkg_line" | sed -nE "s/^package: name='([^']+)'.*/\1/p")
        ver_code=$(printf '%s\n' "$pkg_line" | sed -nE "s/.*versionCode='([^']+)'.*/\1/p")
        ver_name=$(printf '%s\n' "$pkg_line" | sed -nE "s/.*versionName='([^']+)'.*/\1/p")
        if [[ -z $pkg_name || -z $ver_code || -z $ver_name ]]; then
            echo "Failed to parse package metadata for $name: $pkg_line" >&2
            exit 1
        fi
        if [[ -n $expected_app_id && $pkg_name != "$expected_app_id" ]]; then
            echo "Unexpected applicationId for $name: got $pkg_name, expected $expected_app_id" >&2
            exit 1
        fi
    fi

    apk_bytes=$(wc -c < "$dest" | tr -d '[:space:]')
    apk_sha256=$(sha256sum "$dest" | awk '{print $1}')
    printf '%s  %s\n' "$apk_sha256" "$name" >> "$temp/SHA256SUMS"
    printf '%s signer=%s\n' "$name" "$signer" >> "$temp/signing-report.txt"
    printf 'apk=%s applicationId=%s versionCode=%s versionName=%s bytes=%s sha256=%s signer_sha256=%s\n' \
        "$name" "$pkg_name" "$ver_code" "$ver_name" "$apk_bytes" "$apk_sha256" "$signer" >> "$temp/BUILD-INFO.txt"
done

printf 'signer_sha256=%s\n' "$recorded_signer" >> "$temp/BUILD-INFO.txt"
(cd "$temp" && sha256sum -c SHA256SUMS >/dev/null)

mv -- "$temp" "$output"
if [[ $mode == preview ]]; then
    echo "::warning::APK uses a preview signer; updates from other builds may require uninstalling."
else
    echo "Persistent APK signature verified against configured SHA-256 ($recorded_signer)."
fi

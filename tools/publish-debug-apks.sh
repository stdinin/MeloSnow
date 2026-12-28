#!/usr/bin/env bash
# Never upload APKs unless every requested APK passed signature verification.
set -euo pipefail
umask 077
[[ $# == 2 ]] || { echo "usage: bash tools/publish-debug-apks.sh APK_DIRECTORY BUILD_TOOLS_DIRECTORY" >&2; exit 2; }
input=$(realpath "$1")
apksigner=$(realpath "$2")/apksigner
[[ -x $apksigner ]] || { echo "apksigner missing" >&2; exit 1; }
output="$input/../published"
[[ ! -e $output ]] || { echo "Published directory already exists; rebuild first." >&2; exit 1; }
temp=$(mktemp -d "$input/../.publish.XXXXXXXX")
keydir=$(mktemp -d)
trap 'rm -rf -- "$temp" "$keydir"' EXIT
pin=${MELOSNOW_SIGNER_SHA256:-}
mode=preview
if [[ -n ${MELOSNOW_SIGNING_KEYSTORE_B64:-} || -n ${MELOSNOW_SIGNING_PASSWORD:-} || -n $pin ]]; then
    [[ -n ${MELOSNOW_SIGNING_KEYSTORE_B64:-} && -n ${MELOSNOW_SIGNING_PASSWORD:-} && $pin =~ ^[a-fA-F0-9]{64}$ ]] || {
        echo "Incomplete persistent signer configuration; no APK will be published." >&2; exit 1;
    }
    printf %s "$MELOSNOW_SIGNING_KEYSTORE_B64" | base64 --decode > "$keydir/melosnow.p12"
    unset MELOSNOW_SIGNING_KEYSTORE_B64
    mode=persistent
fi
shopt -s nullglob
apks=("$input"/*.apk)
(( ${#apks[@]} > 0 )) || { echo "No APK to publish" >&2; exit 1; }
printf 'mode=%s\n' "$mode" > "$temp/signing-report.txt"
for apk in "${apks[@]}"; do
    dest="$temp/${apk##*/}"
    if [[ $mode == persistent ]]; then
        "$apksigner" sign --ks "$keydir/melosnow.p12" --ks-type PKCS12 --ks-key-alias melosnow \
            --ks-pass env:MELOSNOW_SIGNING_PASSWORD --key-pass env:MELOSNOW_SIGNING_PASSWORD \
            --v4-signing-enabled false --out "$dest" "$apk"
    else
        cp -- "$apk" "$dest"
    fi
    verified=$("$apksigner" verify --print-certs "$dest")
    mapfile -t certs < <(printf '%s\n' "$verified" | sed -nE 's/^Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-fA-F]+)$/\1/p')
    if [[ ${#certs[@]} != 1 || ! ${certs[0]:-} =~ ^[0-9a-fA-F]{64}$ ]]; then
        echo "Expected exactly one signing certificate" >&2; exit 1
    fi
    if [[ $mode == persistent && ${certs[0],,} != ${pin,,} ]]; then
        echo "Signer fingerprint mismatch; no APK will be published." >&2; exit 1
    fi
    printf '%s signer=%s\n' "${apk##*/}" "${certs[0],,}" >> "$temp/signing-report.txt"
done
mv -- "$temp" "$output"
if [[ $mode == preview ]]; then
    echo "::warning::APK uses a preview signer; updates from other builds may require uninstalling."
else
    echo "Persistent APK signature verified against configured SHA-256."
fi

#!/usr/bin/env bash
# Diagnose APK upgrade / overwrite-install compatibility between two APKs (or a connected device).
# Read-only by default; NEVER uninstalls an existing user application.
set -euo pipefail

usage() {
    cat >&2 <<'USAGE'
usage:
  bash tools/verify-upgrade-compat.sh OLD_APK NEW_APK [BUILD_TOOLS_DIR]
  bash tools/verify-upgrade-compat.sh --inspect APK [BUILD_TOOLS_DIR]

Optional env:
  MELOSNOW_SIGNER_SHA256=<64-hex>  Classify signer as persistent vs preview
  ANDROID_HOME / ANDROID_SDK_ROOT  Used to locate build-tools/37.0.0 when BUILD_TOOLS_DIR is omitted
USAGE
    exit 2
}

resolve_build_tools() {
    if [[ -n ${1:-} ]]; then
        realpath "$1"
        return 0
    fi
    local sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
    if [[ -n $sdk && -x "$sdk/build-tools/37.0.0/apksigner" ]]; then
        printf '%s\n' "$sdk/build-tools/37.0.0"
        return 0
    fi
    echo "Android build-tools 37.0.0 not found; pass BUILD_TOOLS_DIR or set ANDROID_HOME." >&2
    exit 1
}

extract_cert_sha256s() {
    printf '%s\n' "$1" | sed -nE \
        's/^(Signer #[0-9]+|V[0-9]+(\.[0-9]+)?( Hybrid [A-Za-z]+)? Signer( #[0-9]+)?( \([^)]+\))?:) certificate SHA-256 digest: ([0-9a-fA-F]{64})[[:space:]]*$/\6/p'
}

inspect_apk() {
    local apk=$1
    local bt=$2
    [[ -f $apk ]] || { echo "APK not found: $apk" >&2; exit 1; }
    local apksigner="$bt/apksigner"
    local aapt="$bt/aapt"
    [[ -x $apksigner && -x $aapt ]] || { echo "apksigner/aapt missing in $bt" >&2; exit 1; }

    python3 -m zipfile -t "$apk" >/dev/null 2>&1 || { echo "CORRUPT_ZIP: $apk" >&2; exit 1; }

    local verified
    verified=$("$apksigner" verify --print-certs -v "$apk" 2>&1) || {
        echo "SIGNATURE_VERIFY_FAILED: $apk" >&2
        printf '%s\n' "$verified" >&2
        exit 1
    }
    mapfile -t certs < <(extract_cert_sha256s "$verified")
    if [[ ${#certs[@]} != 1 ]]; then
        echo "UNEXPECTED_SIGNER_COUNT (${#certs[@]}) for $apk" >&2
        printf '%s\n' "$verified" >&2
        exit 1
    fi
    local signer=${certs[0],,}
    local v2 v3
    v2=$(printf '%s\n' "$verified" | sed -nE 's/^Verified using v2 scheme.*: (true|false)$/\1/p' | head -n1)
    v3=$(printf '%s\n' "$verified" | sed -nE 's/^Verified using v3 scheme.*: (true|false)$/\1/p' | head -n1)

    local badging pkg_line pkg_name ver_code ver_name
    badging=$("$aapt" dump badging "$apk" 2>&1) || {
        echo "BADGING_FAILED: $apk" >&2
        exit 1
    }
    pkg_line=$(printf '%s\n' "$badging" | head -n 1)
    pkg_name=$(printf '%s\n' "$pkg_line" | sed -nE "s/^package: name='([^']+)'.*/\1/p")
    ver_code=$(printf '%s\n' "$pkg_line" | sed -nE "s/.*versionCode='([^']+)'.*/\1/p")
    ver_name=$(printf '%s\n' "$pkg_line" | sed -nE "s/.*versionName='([^']+)'.*/\1/p")
    [[ -n $pkg_name && $ver_code =~ ^[0-9]+$ && -n $ver_name ]] || {
        echo "BADGING_PARSE_FAILED: $pkg_line" >&2
        exit 1
    }

    local kind=unknown
    local pin=${MELOSNOW_SIGNER_SHA256:-}
    if [[ -n $pin ]]; then
        if [[ $signer == "${pin,,}" ]]; then
            kind=persistent
        else
            kind=preview_or_other
        fi
    fi

    printf '%s|%s|%s|%s|%s|%s|%s\n' "$pkg_name" "$ver_code" "$ver_name" "$signer" "$kind" "${v2:-unknown}" "${v3:-unknown}"
}

if [[ ${1:-} == --inspect ]]; then
    [[ $# -ge 2 && $# -le 3 ]] || usage
    bt=$(resolve_build_tools "${3:-}")
    IFS='|' read -r pkg ver vname signer kind v2 v3 < <(inspect_apk "$2" "$bt")
    printf 'apk=%s\napplicationId=%s\nversionCode=%s\nversionName=%s\nsigner_sha256=%s\nsigner_kind=%s\nv2=%s\nv3=%s\n' \
        "$(basename "$2")" "$pkg" "$ver" "$vname" "$signer" "$kind" "$v2" "$v3"
    exit 0
fi

[[ $# -ge 2 && $# -le 3 ]] || usage
old_apk=$1
new_apk=$2
bt=$(resolve_build_tools "${3:-}")

IFS='|' read -r old_pkg old_ver old_vname old_signer old_kind old_v2 old_v3 < <(inspect_apk "$old_apk" "$bt")
IFS='|' read -r new_pkg new_ver new_vname new_signer new_kind new_v2 new_v3 < <(inspect_apk "$new_apk" "$bt")

printf 'old=%s applicationId=%s versionCode=%s versionName=%s signer=%s (%s)\n' \
    "$(basename "$old_apk")" "$old_pkg" "$old_ver" "$old_vname" "$old_signer" "$old_kind"
printf 'new=%s applicationId=%s versionCode=%s versionName=%s signer=%s (%s)\n' \
    "$(basename "$new_apk")" "$new_pkg" "$new_ver" "$new_vname" "$new_signer" "$new_kind"

if [[ $old_pkg != "$new_pkg" ]]; then
    echo "verdict=FAIL_PACKAGE_MISMATCH (different applicationId: $old_pkg vs $new_pkg; installs side-by-side instead of updating)"
    exit 10
fi
if [[ $old_signer != "$new_signer" ]]; then
    echo "verdict=FAIL_SIGNATURE_MISMATCH (INSTALL_FAILED_UPDATE_INCOMPATIBLE: old=$old_signer [$old_kind] vs new=$new_signer [$new_kind]; do NOT auto-uninstall without user backup)"
    exit 11
fi
if (( new_ver < old_ver )); then
    echo "verdict=FAIL_VERSION_DOWNGRADE (INSTALL_FAILED_VERSION_DOWNGRADE: new versionCode $new_ver < old versionCode $old_ver)"
    exit 12
fi

echo "verdict=OK_UPGRADE (compatible in-place update: applicationId=$new_pkg, versionCode $old_ver -> $new_ver, signer=$new_signer [$new_kind])"

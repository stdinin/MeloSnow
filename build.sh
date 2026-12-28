#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
mode=${1:-debug}
case "$mode" in baseline|prepare|debug|release|test) ;; *) echo 'usage: bash build.sh [baseline|prepare|debug|release|test]' >&2; exit 2;; esac
src=upstream/melox
pin=1012f74313c4a69e8052acbf46ab73903c2e1bdf
if [[ ! -e $src/.git ]]; then git submodule update --init --depth=1 -- "$src"; fi
[[ $(git -C "$src" rev-parse HEAD) == "$pin" ]] || { echo "Unexpected MeloX revision; run git submodule update" >&2; exit 1; }
mkdir -p .work
dst="$PWD/.work/$mode"
# Regenerate just the source snapshot. Never reset a developer's submodule checkout.
temp=$(mktemp -d "$PWD/.work/stage.XXXXXXXX")
keydir=""
ks_props=""
cleanup() {
    rm -rf -- "$temp"
    if [[ -n $keydir ]]; then rm -rf -- "$keydir"; fi
    if [[ -n $ks_props ]]; then rm -f -- "$ks_props"; fi
}
trap cleanup EXIT
git -C "$src" archive HEAD | tar -x -C "$temp"
if [[ $mode != baseline ]]; then
    python3 tools/prepare.py "$temp"
fi
if [[ -e "$dst" ]]; then
    [[ -f "$dst/.melosnow-generated" ]] || { echo "Refusing to replace $dst" >&2; exit 1; }
    rm -rf -- "$dst"
fi
touch "$temp/.melosnow-generated"
mv "$temp" "$dst"
echo "Prepared $dst/android"
[[ $mode != prepare ]] || exit 0
cd "$dst/android"
flags=(--no-daemon --max-workers=2 --stacktrace)
if [[ ${GITHUB_ACTIONS:-} == true ]]; then
    flags+=("-Dorg.gradle.jvmargs=-Xmx4g -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8")
fi
build_rev=${MELOSNOW_BUILD_REV:-}
if [[ -z $build_rev && ${GITHUB_ACTIONS:-} == true && ${GITHUB_RUN_NUMBER:-} =~ ^[1-9][0-9]*$ ]]; then
    build_rev=$GITHUB_RUN_NUMBER
fi
if [[ -n $build_rev ]]; then
    [[ $build_rev =~ ^[1-9][0-9]*$ ]] || { echo "MELOSNOW_BUILD_REV must be a positive integer" >&2; exit 1; }
    flags+=("-PmeloxBuildRev=$build_rev")
fi
# Isolate Kotlin compilation and the test workers from dex merging.
bash ./gradlew :app:testDebugUnitTest "${flags[@]}"
if [[ $mode == release ]]; then
    umask 077
    keydir=$(mktemp -d)
    ks_props="$dst/android/keystore.properties"
    if [[ -n ${MELOSNOW_SIGNING_KEYSTORE_B64:-} && -n ${MELOSNOW_SIGNING_PASSWORD:-} ]]; then
        printf %s "$MELOSNOW_SIGNING_KEYSTORE_B64" | base64 --decode > "$keydir/melosnow.p12"
        store_path="$keydir/melosnow.p12"
        store_pass="$MELOSNOW_SIGNING_PASSWORD"
    else
        local_dir=${MELOSNOW_SIGNING_DIR:-"$HOME/.config/melosnow/signing"}
        if [[ -f "$local_dir/melosnow.p12" && -f "$local_dir/password" ]]; then
            store_path="$local_dir/melosnow.p12"
            store_pass=$(tr -d '\r\n' < "$local_dir/password")
        else
            echo "Release build requires persistent signing credentials (MELOSNOW_SIGNING_KEYSTORE_B64 + MELOSNOW_SIGNING_PASSWORD or local ~/.config/melosnow/signing)." >&2
            exit 1
        fi
    fi
    {
        printf 'meloxReleaseStoreFile=%s\n' "$store_path"
        printf 'meloxReleaseStorePassword=%s\n' "$store_pass"
        printf 'meloxReleaseKeyAlias=melosnow\n'
        printf 'meloxReleaseKeyPassword=%s\n' "$store_pass"
    } > "$ks_props"
    chmod 600 "$ks_props"
    bash ./gradlew :app:assembleRelease "${flags[@]}"
elif [[ $mode != test ]]; then
    tasks=(:app:assembleDebug)
    # Compile our Android instrumented smoke tests in CI even without a connected device.
    if [[ $mode == debug && ${GITHUB_ACTIONS:-} == true ]]; then
        tasks+=(:app:compileDebugAndroidTestKotlin)
    fi
    bash ./gradlew "${tasks[@]}" "${flags[@]}"
fi

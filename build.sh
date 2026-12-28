#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
mode=${1:-debug}
case "$mode" in baseline|prepare|debug|test) ;; *) echo 'usage: bash build.sh [baseline|prepare|debug|test]' >&2; exit 2;; esac
src=upstream/melox
pin=1012f74313c4a69e8052acbf46ab73903c2e1bdf
if [[ ! -e $src/.git ]]; then git submodule update --init --depth=1 -- "$src"; fi
[[ $(git -C "$src" rev-parse HEAD) == "$pin" ]] || { echo "Unexpected MeloX revision; run git submodule update" >&2; exit 1; }
mkdir -p .work
dst="$PWD/.work/$mode"
# Regenerate just the source snapshot. Never reset a developer's submodule checkout.
temp=$(mktemp -d "$PWD/.work/stage.XXXXXXXX")
trap 'rm -rf -- "$temp"' EXIT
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
# Isolate Kotlin compilation and the test workers from dex merging.
bash ./gradlew :app:testDebugUnitTest "${flags[@]}"
if [[ $mode != test ]]; then
    tasks=(:app:assembleDebug)
    # Compile our Android instrumented smoke tests in CI even without a connected device.
    if [[ $mode == debug && ${GITHUB_ACTIONS:-} == true ]]; then
        tasks+=(:app:compileDebugAndroidTestKotlin)
    fi
    bash ./gradlew "${tasks[@]}" "${flags[@]}"
fi

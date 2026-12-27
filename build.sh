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
tasks=(:app:testDebugUnitTest)
if [[ $mode != test ]]; then tasks+=(:app:assembleDebug); fi
bash ./gradlew "${tasks[@]}" --no-daemon --max-workers=2 --stacktrace

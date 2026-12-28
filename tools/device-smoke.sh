#!/usr/bin/env bash
# Build a disposable, separately installed application. Never remove the user's normal app.
set -euo pipefail
cd "$(dirname "$0")/.."
[[ $# == 1 ]] || { echo "usage: bash tools/device-smoke.sh ADB_SERIAL" >&2; exit 2; }
serial=$1
command -v adb >/dev/null || { echo "Install Android SDK platform-tools (adb)." >&2; exit 1; }
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
[[ -n $sdk ]] || { echo "Set ANDROID_HOME to the installed Android SDK." >&2; exit 1; }
aapt="$sdk/build-tools/37.0.0/aapt"
[[ -x $aapt ]] || { echo "Install Android SDK build-tools 37.0.0." >&2; exit 1; }
device=(adb -s "$serial")
[[ $("${device[@]}" get-state) == device ]] || { echo "Connect and authorize the selected device." >&2; exit 1; }
abi=$("${device[@]}" shell getprop ro.product.cpu.abi | tr -d '\r')
flags=(--no-daemon --max-workers=2 --stacktrace -PmeloxDebugSamePackage=false
       -PmeloxDebugApplicationIdSuffix=.deviceqa
       -PmeloxTestInstrumentationRunner=androidx.test.runner.AndroidJUnitRunner)
case $abi in
    arm64-v8a|armeabi-v7a) ;;
    x86_64) flags+=(-PmeloxEmulator=true) ;;
    *) echo "Unsupported test ABI: $abi" >&2; exit 1 ;;
esac
bash build.sh prepare
cd .work/prepare/android
bash gradlew :app:assembleDebug :app:assembleDebugAndroidTest "${flags[@]}"
shopt -s nullglob
apps=(app/build/outputs/apk/debug/*"$abi"*.apk)
tests=(app/build/outputs/apk/androidTest/debug/*.apk)
[[ ${#apps[@]} == 1 && ${#tests[@]} == 1 ]] || { echo "Unexpected APK outputs" >&2; exit 1; }
package_name() {
    "$aapt" dump badging "$1" | sed -nE "s/^package: name='([^']+)'.*/\1/p"
}
app=io.github.stdinin.melosnow.deviceqa
[[ $(package_name "${apps[0]}") == "$app" && $(package_name "${tests[0]}") == "$app.test" ]] || {
    echo "QA package isolation check failed; will not install anything." >&2; exit 1;
}
"${device[@]}" install -r -t "${apps[0]}"
"${device[@]}" install -r -t "${tests[0]}"
classes=com.lladlam.melox.core.network.LxSongSearchDeviceTest,com.lladlam.melox.core.provider.lxuser.LxNativeRuntimeInteropTest,com.lladlam.melox.core.music.provider.ImportedSnapshotDeviceTest,com.lladlam.melox.core.music.provider.LibraryTransferDeviceTest,com.lladlam.melox.playback.LxPlaybackDeviceTest
log="$PWD/device-smoke.log"
"${device[@]}" shell am instrument -w -r -e class "$classes" \
    -e lxSoakSeconds "${MELOSNOW_LX_SOAK_SECONDS:-0}" "$app.test/androidx.test.runner.AndroidJUnitRunner" | tee "$log"
grep -Eq '^OK \(13 tests\)' "$log"
if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|INSTRUMENTATION_STATUS_CODE: -[12]' "$log"; then exit 1; fi
echo "Thirteen synthetic Android device smoke tests passed. QA apps remain installed; normal MeloSnow data was not touched."

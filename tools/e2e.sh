#!/bin/bash
# Runs the E2E test in the emulator (AVD ekg-karoo from tools/avd.sh), light and dark, and puts the pictures into build/e2e.
# Usage: tools/e2e.sh [light] [dark]; with SKIP_BUILD=1 it takes the APKs that are already there. "none" only starts the
# emulator for what THEN names.
set -u
cd "$(dirname "$0")/.."
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
ADB="$SDK/platform-tools/adb -s emulator-5584"
OUT=build/e2e
[ -n "${SKIP_BUILD:-}" ] || ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest -q || exit 1
rm -rf "$OUT"; mkdir -p "$OUT/shots"
"$SDK/emulator/emulator" -avd ekg-karoo -port 5584 -no-window -no-audio -no-boot-anim -no-snapshot -wipe-data >"$OUT/emulator.log" 2>&1 &
EMU=$!
trap '$ADB emu kill >/dev/null 2>&1; sleep 3; kill $EMU 2>/dev/null; wait $EMU 2>/dev/null' EXIT
for _ in $(seq 1 120); do
  [ "$($ADB shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break
  kill -0 $EMU 2>/dev/null || { echo "The emulator ended:"; tail -20 "$OUT/emulator.log"; exit 1; }
  sleep 3
done
sleep 10
for s in window_animation_scale transition_animation_scale animator_duration_scale; do $ADB shell settings put global $s 0; done
$ADB shell svc power stayon true
$ADB shell wm dismiss-keyguard
status=0
[ $# = 0 ] && set -- light dark
if [ "$1" = none ]; then set --; else
  $ADB install -r -g app/build/outputs/apk/debug/app-debug.apk >/dev/null || exit 1
  $ADB install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk >/dev/null || exit 1
fi
for theme in "$@"; do
  $ADB shell cmd uimode night "$([ "$theme" = dark ] && echo yes || echo no)" >/dev/null
  sleep 2
  $ADB shell am instrument -w -e theme "$theme" ${E2E_CLASS:+-e class $E2E_CLASS} de.ekgkaroo.test/androidx.test.runner.AndroidJUnitRunner | tee "$OUT/$theme.log"
  grep -q '^OK (' "$OUT/$theme.log" || status=1
done
[ $# = 0 ] || $ADB pull /sdcard/Android/data/de.ekgkaroo/files/shots/. "$OUT/shots/" >/dev/null
$ADB logcat -d -s EKG:* AndroidRuntime:E >"$OUT/logcat.log"
# optional: what else should run while the emulator is there, e.g. tools/smoke.sh
if [ -n "${THEN:-}" ]; then ADB="$ADB" OUT="$OUT" $THEN || status=1; fi
exit $status

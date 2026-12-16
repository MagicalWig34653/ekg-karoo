#!/bin/bash
# Startet den Emulator (AVD ekg-karoo, 480x800, Android 12), fährt den E2E-Test hell und dunkel, holt die Bilder
# nach docs/bilder und beendet den Emulator wieder.
# Aufruf: tools/e2e.sh [hell dunkel]
set -u
cd "$(dirname "$0")/.."
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
ADB="$SDK/platform-tools/adb -s emulator-5584"
export JAVA_HOME="${JAVA_HOME:-$(sed -n 's/^org.gradle.java.home=//p' gradle.properties)}"
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest -q || exit 1
"$SDK/emulator/emulator" -avd ekg-karoo -port 5584 -no-window -no-audio -no-boot-anim -no-snapshot -wipe-data >/tmp/ekg-emulator.log 2>&1 &
EMU=$!
trap '$ADB emu kill >/dev/null 2>&1; sleep 3; kill $EMU 2>/dev/null; wait $EMU 2>/dev/null' EXIT
for i in $(seq 1 120); do
  [ "$($ADB shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break
  kill -0 $EMU 2>/dev/null || { echo "Emulator beendet:"; tail -20 /tmp/ekg-emulator.log; exit 1; }
  sleep 3
done
sleep 10
for s in window_animation_scale transition_animation_scale animator_duration_scale; do $ADB shell settings put global $s 0; done
$ADB shell svc power stayon true
$ADB shell wm dismiss-keyguard
$ADB install -r -g app/build/outputs/apk/debug/app-debug.apk >/dev/null || exit 1
$ADB install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk >/dev/null || exit 1
status=0
mkdir -p docs/bilder
for theme in ${@:-hell dunkel}; do
  $ADB shell cmd uimode night $([ $theme = dunkel ] && echo yes || echo no) >/dev/null
  sleep 2
  $ADB shell am instrument -w -e theme $theme de.ekgkaroo.test/androidx.test.runner.AndroidJUnitRunner | tee /tmp/ekg-e2e-$theme.log
  grep -q '^OK (' /tmp/ekg-e2e-$theme.log || status=1
done
$ADB pull /sdcard/Android/data/de.ekgkaroo/files/shots/. docs/bilder/ >/dev/null
$ADB logcat -d -s EKG:* AndroidRuntime:E >/tmp/ekg-logcat.log
exit $status

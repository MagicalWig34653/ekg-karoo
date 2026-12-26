#!/bin/bash
# Tries the signed release APK itself on a running emulator: install, first start, record sample data by hand, find it in
# the list. With a second, older APK it also proves that the update keeps the recordings.
# Usage: ADB="adb -s emulator-5584" OUT=build/e2e tools/smoke.sh build/release/ekg.apk [older.apk]
set -u
cd "$(dirname "$0")/.."
new="$1"; old="${2:-}"; pkg=de.ekgkaroo
fail() { echo "SMOKE FAILED: $1"; $ADB exec-out screencap -p >"$OUT/shots/smoke-failed.png"; exit 1; }
shot() { sleep 1; $ADB exec-out screencap -p >"$OUT/shots/$1.png"; }
ui() { $ADB exec-out uiautomator dump /dev/tty 2>/dev/null; }
see() { for _ in $(seq 1 20); do ui | grep -qF "$1" && return 0; sleep 1; done; fail "“$1” not on the screen"; }
tap() {
  see "$1"
  local b; b=$(ui | tr '>' '\n' | grep -F "text=\"$1" | tail -1 | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p')
  set -- $b; [ $# = 4 ] || fail "no place to tap"
  $ADB shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2))
}
# Android's question for the Bluetooth permission, which the app asks by itself on the strap page
# its button is found by id: the label is in capitals and the title begins with the same word
allow() {
  sleep 2; ui | grep -qF "nearby devices" || return 0
  shot smoke-0-permission
  set -- $(ui | tr '>' '\n' | grep -F 'id/permission_allow_button"' | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p')
  [ $# = 4 ] || fail "no button to allow with"
  $ADB shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2))
}
$ADB uninstall $pkg >/dev/null 2>&1
$ADB install "${old:-$new}" | grep -q Success || fail "installation"
$ADB shell am start -W -n $pkg/.MainActivity >/dev/null
tap "Verstanden"; allow; tap "Aufzeichnungen"; see "Noch keine Aufzeichnung"
# the start key of the data field, as the Karoo sends it; the receiver is not exported, so as root
$ADB root >/dev/null 2>&1; sleep 2
send() { $ADB shell am broadcast -n $pkg/.ActionReceiver -a "$1" >/dev/null; }
send start; sleep 14; send marker; sleep 6
$ADB shell am start -W -n $pkg/.MainActivity --es screen list >/dev/null
see "läuft gerade"; shot smoke-1-recording
send stop; sleep 1; send stop; sleep 1
# size, checksum and name of every recording file, to see that not one byte of them is lost
files=/data/data/$pkg/files/recordings
before=$($ADB shell "cd $files && for f in *; do echo \$(stat -c %s \$f) \$(sha256sum <\$f | cut -c1-64) \$f; done" | tr -d '\r')
[ -n "$before" ] || fail "no recording file"
echo "$before"
if [ -n "$old" ]; then
  $ADB install -r "$new" | grep -q Success || fail "update"
fi
$ADB shell am force-stop $pkg
$ADB shell am start -W -n $pkg/.MainActivity --es screen list >/dev/null
see "BEISPIELDATEN"; see "1 Marker"; shot smoke-2-after-restart
# the app may only have appended (the closing block); what was there before is unchanged
echo "$before" | while read -r size sum f; do
  [ "$($ADB shell "head -c $size $files/$f | sha256sum" </dev/null | cut -c1-64)" = "$sum" ] || exit 1
done || fail "a recording file changed"
$ADB shell am start -W -n $pkg/.MainActivity --es screen strap >/dev/null
allow; see "Gurt wählen"; shot smoke-2b-strap
$ADB shell dumpsys package $pkg | grep -q "BLUETOOTH_CONNECT: granted=true" || fail "the app did not get the Bluetooth permission"
# the launcher's app list with the icon, light and dark. This launcher keeps the icon of the moment of installation, so
# the APK is installed once more in each theme.
for night in no yes; do
  $ADB shell cmd uimode night $night >/dev/null; sleep 3
  $ADB install -r "$new" | grep -q Success || fail "installation in night mode $night"
  $ADB shell input keyevent KEYCODE_HOME; sleep 5
  $ADB shell input swipe 240 700 240 100 300
  see "EKG"; shot "smoke-3-launcher-night-$night"
done
$ADB shell cmd uimode night no >/dev/null
[ "$($ADB shell dumpsys package $pkg | sed -n 's/.*versionName=//p' | head -1 | tr -d '\r')" ] || fail "version"
$ADB logcat -d -b crash | grep -q "$pkg" && fail "crash in the log"
echo "SMOKE OK $($ADB shell dumpsys package $pkg | sed -n 's/.*\(versionCode=[0-9]*\).*/\1/p' | head -1)"

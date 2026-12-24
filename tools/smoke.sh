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
$ADB uninstall $pkg >/dev/null 2>&1
$ADB install "${old:-$new}" | grep -q Success || fail "installation"
$ADB shell am start -W -n $pkg/.MainActivity >/dev/null
tap "Verstanden"; tap "Aufzeichnungen"; see "Noch keine Aufzeichnung"
# the start key of the data field, as the Karoo sends it; the receiver is not exported, so as root
$ADB root >/dev/null 2>&1; sleep 2
send() { $ADB shell am broadcast -n $pkg/.ActionReceiver -a "$1" >/dev/null; }
send start; sleep 14; send marker; sleep 6
$ADB shell am start -W -n $pkg/.MainActivity --es screen list >/dev/null
see "läuft gerade"; shot smoke-1-recording
send stop; sleep 1; send stop; sleep 1
if [ -n "$old" ]; then
  $ADB install -r "$new" | grep -q Success || fail "update"
fi
$ADB shell am force-stop $pkg
$ADB shell am start -W -n $pkg/.MainActivity --es screen list >/dev/null
see "BEISPIELDATEN"; see "1 Marker"; shot smoke-2-after-restart
[ "$($ADB shell dumpsys package $pkg | sed -n 's/.*versionName=//p' | head -1 | tr -d '\r')" ] || fail "version"
$ADB logcat -d -b crash | grep -q "$pkg" && fail "crash in the log"
echo "SMOKE OK $($ADB shell dumpsys package $pkg | sed -n 's/.*\(versionCode=[0-9]*\).*/\1/p' | head -1)"

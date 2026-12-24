#!/bin/bash
# Creates the emulator for tools/e2e.sh: AVD ekg-karoo, the size of a Karoo 3 (480x800, 300 dpi), Android 12.
set -eu
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BIN="$SDK/cmdline-tools/latest/bin"
case "$(uname -m)" in arm64|aarch64) abi=arm64-v8a ;; *) abi=x86_64 ;; esac
image="system-images;android-31;default;$abi"
yes 2>/dev/null | "$BIN/sdkmanager" platform-tools emulator "$image" >/dev/null
echo no | "$BIN/avdmanager" create avd --force -n ekg-karoo -k "$image" >/dev/null
ini="${ANDROID_AVD_HOME:-$HOME/.android/avd}/ekg-karoo.avd/config.ini"
grep -vE '^(hw\.lcd\.(width|height|density)|hw\.ramSize|hw\.keyboard|disk\.dataPartition\.size) *=' "$ini" >"$ini.new"
cat >>"$ini.new" <<'INI'
hw.lcd.width=480
hw.lcd.height=800
hw.lcd.density=300
hw.ramSize=2048
hw.keyboard=yes
disk.dataPartition.size=6442450944
INI
mv "$ini.new" "$ini"

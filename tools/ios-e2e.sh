#!/bin/bash
# E2E der iPhone-App: eigener Simulator, UI-Tests hell und dunkel, danach die exportierten Dateien nachprüfen.
# Bilder nach docs/bilder/iphone/. Braucht xcodegen.
# Aufruf: sim-sperre.py -- sparsam tools/ios-e2e.sh [-only-testing:EKGUITests/E2ETests/testName …]
set -eu
cd "$(dirname "$0")/.."
ROOT="$PWD"
(cd ios && xcodegen generate -q)
UDID=$(xcrun simctl create "EKG E2E $$" com.apple.CoreSimulator.SimDeviceType.iPhone-17e com.apple.CoreSimulator.SimRuntime.iOS-27-3)
trap 'xcrun simctl shutdown "$UDID" >/dev/null 2>&1 || true; xcrun simctl delete "$UDID"' EXIT
status=0
TEST_RUNNER_SHOTS_DIR="$ROOT/docs/bilder/iphone" xcodebuild test -project ios/EKG.xcodeproj -scheme EKG \
  -destination "id=$UDID" -derivedDataPath ios/build/dd -collect-test-diagnostics never \
  -parallel-testing-enabled NO "$@" || status=$?

# Jeder Export im Dateien-Ordner der App muss zu seiner Prüfsumme passen und als EDF+ lesbar sein
xcrun simctl boot "$UDID" >/dev/null 2>&1 || true
if DATA=$(xcrun simctl get_app_container "$UDID" de.linolaske.ekg data 2>/dev/null); then
  n=0
  for sums in "$DATA"/Documents/*.sha256; do
    [ -e "$sums" ] || break
    base="${sums%.sha256}"
    (cd "$DATA/Documents" && shasum -a 256 -c "$sums") || status=1
    [ "$(head -c 8 "$base.edf")" = "0       " ] || { echo "kein EDF: $base.edf"; status=1; }
    echo "$(basename "$base"): $(($(wc -l < "$base.csv") - 1)) Werte, $(grep -c '^marker,' "$base.ereignisse.csv") Marker"
    n=$((n + 1))
  done
  echo "Exporte geprüft: $n"
  [ "$n" -gt 0 ] || [ "$#" -gt 0 ] || status=1
else
  echo "App nicht installiert"; status=1
fi
exit $status

#!/bin/bash
# Schreibt build/release/manifest.json und legt die APK daneben. Lädt nichts hoch: veröffentlichen nur mit Linos Ja.
# Aufruf: tools/manifest.sh <Basis-URL, unter der beide Dateien später liegen> ["Was ist neu"]
set -eu
cd "$(dirname "$0")/.."
base="${1:?Basis-URL fehlt}"; notes="${2:-}"
export JAVA_HOME="${JAVA_HOME:-$(sed -n 's/^org.gradle.java.home=//p' gradle.properties)}"
./gradlew :app:assembleDebug -q "-Pekg.manifestUrl=$base/manifest.json"
mkdir -p build/release
cp app/build/outputs/apk/debug/app-debug.apk build/release/ekg.apk
python3 -I - "$base" "$notes" <<'PY'
import json, re, sys
g = open("app/build.gradle.kts").read()
json.dump({
    "label": "EKG", "packageName": "de.ekgkaroo", "latestApkUrl": sys.argv[1] + "/ekg.apk",
    "latestVersion": re.search(r'versionName = "([^"]+)"', g)[1],
    "latestVersionCode": int(re.search(r'versionCode = (\d+)', g)[1]),
    "releaseNotes": sys.argv[2],
}, open("build/release/manifest.json", "w"), ensure_ascii=False, indent=2)
PY
cat build/release/manifest.json

#!/bin/sh
# Makes the two files of a release from a signed app file.
# Usage: ./release-files.sh APP.apk OUTPUT-FOLDER
# What is new comes from Notes.kt. The rules for it are checked first.
# Needs aapt2 from the Android build tools on the PATH.
set -e
(cd "$(dirname "$0")/android" && ./gradlew -q :app:testDebugUnitTest --rerun)
news="$(dirname "$0")/android/app/build/change-notes.txt"
info=$(aapt2 dump badging "$1" | head -1)
mkdir -p "$2"
cp "$1" "$2/MessageApp.apk"
CODE=$(echo "$info" | sed "s/.*versionCode='\([0-9]*\)'.*/\1/") NAME=$(echo "$info" | sed "s/.*versionName='\([^']*\)'.*/\1/") NOTES=$(cat "$news") \
SUM=$(sha256sum "$2/MessageApp.apk" | cut -d' ' -f1) python3 -c '
import json, os
e = os.environ
print(json.dumps({"versionCode": int(e["CODE"]), "versionName": e["NAME"], "notes": e["NOTES"], "file": "MessageApp.apk", "sha256": e["SUM"]}, indent=2))' > "$2/update.json"

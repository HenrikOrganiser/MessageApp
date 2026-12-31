#!/bin/sh
# Puts a signed app file in the folder release, where the app looks for updates.
# Usage: ./release-files.sh APP.apk
# What is new comes from Notes.kt. The rules for it are checked first.
# Needs aapt2 from the Android build tools on the PATH.
set -e
cd "$(dirname "$0")"
(cd android && ./gradlew -q :app:testDebugUnitTest --rerun)
info=$(aapt2 dump badging "$1" | head -1)
CODE=$(echo "$info" | sed "s/.*versionCode='\([0-9]*\)'.*/\1/")
NAME=$(echo "$info" | sed "s/.*versionName='\([^']*\)'.*/\1/")
mkdir -p release
rm -f release/*.apk
# The version is in the name, so an old copy in a cache is never taken for the new one.
FILE="MessageApp-$NAME.apk"
cp "$1" "release/$FILE"
export CODE NAME FILE
NOTES=$(cat android/app/build/change-notes.txt) SUM=$(sha256sum "release/$FILE" | cut -d' ' -f1) python3 -c '
import json, os
e = os.environ
print(json.dumps({"versionCode": int(e["CODE"]), "versionName": e["NAME"], "notes": e["NOTES"], "file": e["FILE"], "sha256": e["SUM"]}, indent=2))' > release/update.json

#!/bin/sh
# Builds the shared Go code into a library for the Android app.
# Needs Go, the Android SDK and NDK, and gomobile/gobind on the PATH.
set -e
cd "$(dirname "$0")"
mkdir -p android/app/libs
gomobile bind -target="${1:-android/arm64}" -androidapi 33 -javapkg app.messageapp.go -trimpath \
  -ldflags="-s -w" -o android/app/libs/core.aar ./core ./testpartner

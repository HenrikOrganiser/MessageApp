# MessageApp

A small Android app for private messages between two people, with its own server.

- Text, photos, voice messages and other files, with search and receipts for delivered and read.
- Web links in messages can be tapped.
- Swipe a message to reply to it. People can delete their own messages from both phones and the server.
- Parts of a message can be hidden, and then need a fingerprint or the phone's PIN to be read.
- Photos, videos, files and text can be shared to the chat from other apps. Nothing is sent before the person taps Send.
- Everything is encrypted on the phones. The server stores and passes on what it can't read.
- If the server is off, messages wait on the phone and are sent later.
- The app file and this repository hold no names, addresses or keys. Those are added with QR codes when the phones are set up.

## What is here

| Folder | What it is |
| --- | --- |
| `core` | Keys, encryption, signatures and the message format. Shared by everything else. |
| `server`, `cmd/server` | The server, one program without other services. |
| `client` | A small client in Go, used by the test partner and the tests. |
| `testpartner` | A pretend partner with a server of its own that runs inside the app. |
| `android` | The app, in Kotlin. |

## How it is protected

- Each message and photo is one [age](https://age-encryption.org) file for every device in the chat and for a recovery key on paper. A photo file holds only the photo, so the ordinary `age` program and the recovery key turn it back into a picture.
- Each message is signed by the device that wrote it. The signature covers the content, the photo's hash, the chat, the message ID and a running number, so a changed, moved or missing message is noticed.
- Devices trust only keys they have scanned from each other's screens. The server can't add its own.
- Every call to the server is signed by a registered device. Everything else is refused.
- On the phone, the database is encrypted with a key held by the phone's secure hardware. Photos are stored encrypted and opened in memory.
- Hidden text is encrypted a second time inside the message, for a separate key on each phone and for the recovery key. The phone's secure hardware only unlocks that key after a fingerprint or the phone's PIN, once each time. A message hidden afterwards is locked by each phone from its own copy. The server still holds the message as it was first sent, encrypted like any other, so a restore must apply `hide`.
- The wake-up signal through Firebase is empty.

There is no forward secrecy: someone who gets a device's key or the recovery key, and the stored files, can read old messages. That is the price of a restore that needs only one key.

A person may have several devices. The server and the message format already allow it, so a computer can be added later.

## Not built yet

Backup and restore, getting the chat back if both phones are lost, videos, and use from a computer.

## Building

You need Go, JDK 21, the Android SDK and NDK, and gomobile:

    go install golang.org/x/mobile/cmd/gomobile golang.org/x/mobile/cmd/gobind
    ./build-core.sh
    cd android && ./gradlew assembleRelease

Set `APP_KEY_FILE` and `APP_KEY_PASSWORD` to sign the app. The key must never be put in this repository.

## Updates

The app looks for a new version in the folder `release` here, which holds the app file and an `update.json` made by `./release-files.sh`. Before it hands the file to Android, the app checks its hash, package name and version, and that it has the same signature as the installed app.

## Change notes and the data page

Every version gets its change notes in `Notes.kt` before it is built. When anything the app saves or sends changes, the page "Where your data is stored" and the change notes are updated in the same version and marked. `./gradlew :app:testDebugUnitTest` checks this, and `release-files.sh` refuses to make a release without it. When a new version starts, copy the page of the last one from `android/app/build/` to `android/app/src/test/resources/`.

## Testing

    go test ./...

The tests on an emulator need `./build-core.sh android/arm64,android/amd64`. For the test with two phones, start a server and pass its setup code on:

    CODE=$(go run ./cmd/server setup -data /tmp/chat -url http://127.0.0.1:8080 -text)
    go run ./cmd/server run -data /tmp/chat &
    adb reverse tcp:8080 tcp:8080
    adb shell am instrument -w -e code "'$CODE'" app.messageapp.test/androidx.test.runner.AndroidJUnitRunner

## Running the server

    server setup -data DIR -url https://ADDRESS
    server run -data DIR -listen 127.0.0.1:8080 -firebase KEYFILE

It speaks plain HTTP on the local address, so put a tunnel or proxy with TLS in front of it. The app refuses addresses without https.

## Licences of others

The font is [Nunito](https://github.com/googlefonts/nunito), under the SIL Open Font License 1.1. The licence is in `android/app/src/main/assets/NUNITO-OFL.txt`. The icons are drawn for this app.

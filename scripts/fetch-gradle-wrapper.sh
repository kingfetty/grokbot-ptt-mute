#!/bin/sh
# Downloads the official gradle-wrapper.jar (the repo does not ship binaries) and verifies its checksum.
set -eu
cd "$(dirname "$0")/.."
URL="https://raw.githubusercontent.com/gradle/gradle/v8.11.1/gradle/wrapper/gradle-wrapper.jar"
SHA="2db75c40782f5e8ba1fc278a5574bab070adccb2d21ca5a6e5ed840888448046"
OUT="gradle/wrapper/gradle-wrapper.jar"
curl -fsSL "$URL" -o "$OUT"
echo "$SHA  $OUT" | sha256sum -c -
chmod +x gradlew
echo "OK: run ./gradlew assembleDebug"

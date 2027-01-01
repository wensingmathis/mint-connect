#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
ANDROID_DIR="$ROOT/android"
DIST="$ROOT/dist"
if [ -z "${ANDROID_HOME:-}" ] && [ -z "${ANDROID_SDK_ROOT:-}" ]; then
  if [ -d /home/mathis/.local/share/android-sdk ]; then
    ANDROID_HOME=/home/mathis/.local/share/android-sdk
    export ANDROID_HOME ANDROID_SDK_ROOT="$ANDROID_HOME"
  fi
fi
if [ -n "${ANDROID_HOME:-}" ] && [ ! -f "$ANDROID_DIR/local.properties" ]; then
  printf 'sdk.dir=%s\n' "$ANDROID_HOME" > "$ANDROID_DIR/local.properties"
fi
mkdir -p "$DIST"
cd "$ANDROID_DIR"
if [ -x ./gradlew ]; then
  ./gradlew test assembleDebug
else
  gradle test assembleDebug
fi
cp app/build/outputs/apk/debug/app-debug.apk "$DIST/MintConnect.apk"
printf 'APK de développement signé avec la clé de debug : %s\n' "$DIST/MintConnect.apk"

#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
test -s "$ROOT/dist/mint-connect.deb"
dpkg-deb --info "$ROOT/dist/mint-connect.deb" >/dev/null
dpkg-deb --contents "$ROOT/dist/mint-connect.deb" | grep '/usr/bin/mint-connect' >/dev/null
dpkg-deb --contents "$ROOT/dist/mint-connect.deb" | grep '/usr/share/applications/mint-connect.desktop' >/dev/null
dpkg-deb --contents "$ROOT/dist/mint-connect.deb" | grep '/usr/share/icons/hicolor/scalable/apps/mint-connect.svg' >/dev/null
dpkg-deb --contents "$ROOT/dist/mint-connect.deb" | grep '/usr/share/icons/hicolor/512x512/apps/mint-connect.png' >/dev/null
test -s "$ROOT/dist/MintConnect.apk"
if command -v aapt >/dev/null 2>&1; then
  AAPT=$(command -v aapt)
elif [ -n "$SDK" ] && [ -x "$SDK/build-tools/35.0.0/aapt" ]; then
  AAPT="$SDK/build-tools/35.0.0/aapt"
else
  AAPT=
fi
if [ -n "$AAPT" ]; then
  "$AAPT" dump badging "$ROOT/dist/MintConnect.apk" | sed -n '1,12p'
else
  echo 'aapt non trouvé ; APK présent mais inspection des métadonnées non exécutée' >&2
fi
if command -v apksigner >/dev/null 2>&1; then
  APKSIGNER=$(command -v apksigner)
elif [ -n "$SDK" ] && [ -x "$SDK/build-tools/35.0.0/apksigner" ]; then
  APKSIGNER="$SDK/build-tools/35.0.0/apksigner"
else
  APKSIGNER=
fi
if [ -n "$APKSIGNER" ]; then
  "$APKSIGNER" verify --verbose "$ROOT/dist/MintConnect.apk"
else
  echo 'apksigner non trouvé ; signature non revérifiée' >&2
fi
printf 'Vérifications de structure terminées.\n'

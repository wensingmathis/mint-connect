#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
DIST="$ROOT/dist"
STAGE=$(mktemp -d "${TMPDIR:-/tmp}/mint-connect-deb.XXXXXX")
trap 'rm -rf "$STAGE"' EXIT INT TERM
mkdir -p "$DIST" "$STAGE/DEBIAN" \
  "$STAGE/usr/bin" "$STAGE/usr/lib/mint-connect" \
  "$STAGE/usr/share/applications" "$STAGE/usr/share/icons/hicolor/scalable/apps" \
  "$STAGE/usr/share/icons/hicolor/512x512/apps" "$STAGE/usr/share/doc/mint-connect" \
  "$STAGE/usr/share/doc/mint-connect/resources"
cp -a "$ROOT/linux/mint_connect" "$STAGE/usr/lib/mint-connect/"
find "$STAGE/usr/lib/mint-connect" -type d -name __pycache__ -prune -exec rm -rf {} +
cp "$ROOT/packaging/debian/control" "$STAGE/DEBIAN/control"
cat > "$STAGE/usr/bin/mint-connect" <<'EOF'
#!/bin/sh
PYTHONPATH=/usr/lib/mint-connect${PYTHONPATH:+:$PYTHONPATH} exec /usr/bin/python3 -m mint_connect "$@"
EOF
chmod 755 "$STAGE/usr/bin/mint-connect"
cp "$ROOT/packaging/mint-connect.desktop" "$STAGE/usr/share/applications/"
cp "$ROOT/resources/mint-connect.svg" "$STAGE/usr/share/icons/hicolor/scalable/apps/mint-connect.svg"
cp "$ROOT/resources/mint-connect.png" "$STAGE/usr/share/icons/hicolor/512x512/apps/mint-connect.png"
cp "$ROOT/README.md" "$STAGE/usr/share/doc/mint-connect/README.md"
cp "$ROOT/resources/mint-connect.png" "$STAGE/usr/share/doc/mint-connect/resources/mint-connect.png"
cp "$ROOT/docs/INSTALL.md" "$STAGE/usr/share/doc/mint-connect/INSTALL.md"
cp "$ROOT/packaging/debian/copyright" "$STAGE/usr/share/doc/mint-connect/copyright"
if [ -f /usr/share/common-licenses/GPL-3 ]; then
  cp /usr/share/common-licenses/GPL-3 "$STAGE/usr/share/doc/mint-connect/GPL-3"
fi
find "$STAGE" -type d -exec chmod 755 {} +
find "$STAGE/usr/lib/mint-connect" -type f -exec chmod 644 {} +
dpkg-deb --build --root-owner-group "$STAGE" "$DIST/mint-connect.deb" >/dev/null
printf 'Paquet créé : %s\n' "$DIST/mint-connect.deb"
dpkg-deb --info "$DIST/mint-connect.deb" | sed -n '1,18p'

#!/usr/bin/env bash
# Build the Fedora server release artifacts:
#   dist/wkb                                  (self-contained Python zipapp)
#   dist/wifi-keyboard-bridge-server-<ver>.tar.gz
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SERVER="$ROOT/fedora-server"
DIST="$ROOT/dist"
VERSION="$(python3 - "$SERVER/src/wkb/__init__.py" <<'EOF'
import re, sys
print(re.search(r'__version__ = "([^"]+)"', open(sys.argv[1]).read()).group(1))
EOF
)"
PKG="wifi-keyboard-bridge-server-$VERSION"

echo "==> Building wkb zipapp ($VERSION)"
rm -rf "$DIST/wkb-build" "$DIST/$PKG"
mkdir -p "$DIST/wkb-build" "$DIST/$PKG/packaging"
cp -r "$SERVER/src/wkb" "$DIST/wkb-build/wkb"
find "$DIST/wkb-build" -name '__pycache__' -type d -prune -exec rm -rf {} +
python3 -m zipapp "$DIST/wkb-build" -m "wkb.cli:main" -p "/usr/bin/env python3" -o "$DIST/$PKG/wkb"
chmod 0755 "$DIST/$PKG/wkb"
cp "$DIST/$PKG/wkb" "$DIST/wkb"

cp "$SERVER/packaging/"* "$DIST/$PKG/packaging/"
cp "$ROOT/scripts/install.sh" "$ROOT/scripts/uninstall.sh" "$DIST/$PKG/"
chmod 0755 "$DIST/$PKG/install.sh" "$DIST/$PKG/uninstall.sh"
cp "$ROOT/docs/INSTALL-fa.md" "$DIST/$PKG/README-fa.md" 2>/dev/null || true
cp "$ROOT/README.md" "$DIST/$PKG/README.md" 2>/dev/null || true

tar -C "$DIST" -czf "$DIST/$PKG.tar.gz" "$PKG"
rm -rf "$DIST/wkb-build" "$DIST/$PKG"
echo "==> $DIST/$PKG.tar.gz"
ls -lh "$DIST/$PKG.tar.gz" "$DIST/wkb"

#!/usr/bin/env bash
# WiFi Keyboard Bridge — Fedora installer
#
#   From a release tarball:   ./install.sh [--autostart|--no-autostart]
#   From the git checkout:    scripts/install.sh [--autostart|--no-autostart]
#
# Everything is installed per-user under ~/.local; sudo is used once, only for
# the uinput udev rule, module autoload and (if needed) the "input" group.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SERVICE_NAME="wifi-keyboard-bridge.service"
INSTALL_DIR="$HOME/.local/share/wifi-keyboard-bridge"
BIN_DIR="$HOME/.local/bin"
SYSTEMD_DIR="${XDG_CONFIG_HOME:-$HOME/.config}/systemd/user"
DESKTOP_DIR="${XDG_DATA_HOME:-$HOME/.local/share}/applications"
UDEV_RULE="/etc/udev/rules.d/99-wifi-keyboard-bridge.rules"
MODULES_CONF="/etc/modules-load.d/wifi-keyboard-bridge.conf"
AUTOSTART="ask"

say()  { printf '\033[1;36m==>\033[0m %s\n' "$*"; }
ok()   { printf '\033[1;32m  ✓\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m  !\033[0m %s\n' "$*" >&2; }
die()  { printf '\033[1;31m  ✗\033[0m %s\n' "$*" >&2; exit 1; }

usage() {
  cat <<'EOF'
Usage: install.sh [--autostart | --no-autostart]

  --autostart      enable the systemd user service (starts at desktop login)
  --no-autostart   do not enable the service (start manually with "wkb run")
  (default: asks when run in a terminal, otherwise does not enable)
EOF
}

for arg in "$@"; do
  case "$arg" in
    --autostart) AUTOSTART="yes" ;;
    --no-autostart) AUTOSTART="no" ;;
    -h|--help) usage; exit 0 ;;
    *) echo "Unknown option: $arg" >&2; usage; exit 2 ;;
  esac
done

find_packaging() {
  for d in "$SCRIPT_DIR/packaging" "$SCRIPT_DIR/fedora-server/packaging" "$SCRIPT_DIR/../fedora-server/packaging"; do
    if [ -d "$d" ]; then echo "$d"; return 0; fi
  done
  return 1
}

PACKAGING_DIR="$(find_packaging || true)"

say "WiFi Keyboard Bridge installer"
[ "$(uname -s)" = "Linux" ] || die "This installer is for Linux (Fedora)."

# --- prerequisites -----------------------------------------------------------
command -v python3 >/dev/null 2>&1 || die "python3 not found — run: sudo dnf install python3"
python3 -c 'import sys; sys.exit(0 if sys.version_info >= (3, 9) else 1)' || die "Python 3.9+ is required"
ok "python3 $(python3 -c 'import platform; print(platform.python_version())')"

if ! command -v openssl >/dev/null 2>&1; then
  warn "openssl not found — installing it (sudo dnf install -y openssl)"
  sudo dnf install -y openssl || die "could not install openssl"
fi
ok "openssl available"

if ! command -v wl-copy >/dev/null 2>&1; then
  warn "wl-copy not found — installing wl-clipboard (needed to paste Unicode text)"
  sudo dnf install -y wl-clipboard || die "could not install wl-clipboard"
fi
ok "wl-copy available"

# --- install the wkb launcher ------------------------------------------------
say "Installing wkb launcher to $BIN_DIR/wkb"
mkdir -p "$BIN_DIR" "$INSTALL_DIR"
if [ -f "$SCRIPT_DIR/wkb" ]; then
  install -m 0755 "$SCRIPT_DIR/wkb" "$BIN_DIR/wkb"
elif [ -d "$SCRIPT_DIR/fedora-server/src/wkb" ] || [ -d "$SCRIPT_DIR/../fedora-server/src/wkb" ]; then
  if [ -d "$SCRIPT_DIR/fedora-server/src/wkb" ]; then SRC="$SCRIPT_DIR/fedora-server/src/wkb"; else SRC="$SCRIPT_DIR/../fedora-server/src/wkb"; fi
  TMP="$(mktemp -d)"
  cp -r "$SRC" "$TMP/wkb"
  python3 -m zipapp "$TMP" -m "wkb.cli:main" -p "/usr/bin/env python3" -o "$BIN_DIR/wkb"
  chmod 0755 "$BIN_DIR/wkb"
  rm -rf "$TMP"
else
  die "wkb launcher not found next to install.sh; run this script from the release tarball or the git checkout"
fi
ok "$("$BIN_DIR/wkb" version)"
# Keep a copy for reference/uninstall bookkeeping.
cp -f "$BIN_DIR/wkb" "$INSTALL_DIR/wkb"

# --- voice-to-text helper ----------------------------------------------------
if [ -f "$SCRIPT_DIR/tinyasr_cli" ]; then
  install -m 0755 "$SCRIPT_DIR/tinyasr_cli" "$INSTALL_DIR/tinyasr_cli"
  ok "voice-to-text engine installed (tinyasr)"
  if "$BIN_DIR/wkb" models >/dev/null 2>&1; then
    ok "Persian speech model ready"
  else
    warn "speech model download failed; run \"wkb models\" later (needs internet once)"
  fi
else
  warn "tinyasr_cli not found next to install.sh; voice-to-text needs scripts/build-tinyasr-cli.sh"
fi

# --- uinput access -----------------------------------------------------------
NEED_RELOGIN=0
if [ -c /dev/uinput ] && [ -w /dev/uinput ]; then
  ok "/dev/uinput already writable for $USER"
  # Install the persistent udev rule opportunistically (only with passwordless sudo).
  if [ ! -f "$UDEV_RULE" ] && [ -n "$PACKAGING_DIR" ] && sudo -n true 2>/dev/null; then
    sudo install -Dm644 "$PACKAGING_DIR/99-wifi-keyboard-bridge.rules" "$UDEV_RULE"
    sudo install -Dm644 "$PACKAGING_DIR/wifi-keyboard-bridge-modules.conf" "$MODULES_CONF"
    sudo udevadm control --reload-rules 2>/dev/null || true
    ok "persistent udev rule installed"
  fi
else
  say "Configuring uinput access (sudo password may be asked once)"
  if [ -n "$PACKAGING_DIR" ]; then
    sudo install -Dm644 "$PACKAGING_DIR/99-wifi-keyboard-bridge.rules" "$UDEV_RULE"
    sudo install -Dm644 "$PACKAGING_DIR/wifi-keyboard-bridge-modules.conf" "$MODULES_CONF"
  else
    die "packaging files not found (expected next to install.sh)"
  fi
  sudo modprobe uinput 2>/dev/null || warn "modprobe uinput failed; it will load at next boot"
  sudo udevadm control --reload-rules 2>/dev/null || true
  sudo udevadm trigger --name-match=uinput 2>/dev/null || true
  if ! id -nG "$USER" | tr ' ' '\n' | grep -qx input; then
    sudo usermod -aG input "$USER" || warn "could not add $USER to the input group"
    NEED_RELOGIN=1
  fi
  if [ -w /dev/uinput ]; then ok "uinput ready"; else warn "uinput will be usable after you log out and back in"; fi
fi

# --- desktop launcher --------------------------------------------------------
if [ -n "$PACKAGING_DIR" ] && [ -f "$PACKAGING_DIR/wifi-keyboard-bridge.desktop" ]; then
  mkdir -p "$DESKTOP_DIR"
  sed "s|@WKB@|$BIN_DIR/wkb|g" "$PACKAGING_DIR/wifi-keyboard-bridge.desktop" > "$DESKTOP_DIR/wifi-keyboard-bridge.desktop"
  chmod 644 "$DESKTOP_DIR/wifi-keyboard-bridge.desktop"
  if [ -f "$PACKAGING_DIR/wifi-keyboard-bridge-panel.desktop" ]; then
    sed "s|@WKB@|$BIN_DIR/wkb|g" "$PACKAGING_DIR/wifi-keyboard-bridge-panel.desktop" > "$DESKTOP_DIR/wifi-keyboard-bridge-panel.desktop"
    chmod 644 "$DESKTOP_DIR/wifi-keyboard-bridge-panel.desktop"
  fi
  command -v update-desktop-database >/dev/null 2>&1 && update-desktop-database "$DESKTOP_DIR" >/dev/null 2>&1 || true
  ok "Desktop launcher installed (menu: WiFi Keyboard Bridge)"
  # Also drop a clickable icon on the desktop itself: one click starts the server
  # and the phone app connects by itself.
  USER_DESKTOP="$(xdg-user-dir DESKTOP 2>/dev/null || true)"
  if [ -n "$USER_DESKTOP" ] && [ "$USER_DESKTOP" != "$HOME" ] && [ -d "$USER_DESKTOP" ]; then
    cp -f "$DESKTOP_DIR/wifi-keyboard-bridge.desktop" "$USER_DESKTOP/wifi-keyboard-bridge.desktop"
    chmod 0755 "$USER_DESKTOP/wifi-keyboard-bridge.desktop"
    ok "Desktop icon installed: $USER_DESKTOP/wifi-keyboard-bridge.desktop"
  fi
fi

# --- systemd user service ----------------------------------------------------
if [ -n "$PACKAGING_DIR" ] && [ -f "$PACKAGING_DIR/$SERVICE_NAME" ]; then
  mkdir -p "$SYSTEMD_DIR"
  install -m644 "$PACKAGING_DIR/$SERVICE_NAME" "$SYSTEMD_DIR/$SERVICE_NAME"
  systemctl --user daemon-reload 2>/dev/null || true
  if [ "$AUTOSTART" = "ask" ]; then
    if [ -t 0 ]; then
      printf 'Enable automatic start at desktop login (systemd user service)? [y/N] '
      read -r answer || answer=""
      case "$answer" in [yY]|[yY][eE][sS]) AUTOSTART="yes" ;; *) AUTOSTART="no" ;; esac
    else
      AUTOSTART="no"
    fi
  fi
  if [ "$AUTOSTART" = "yes" ]; then
    systemctl --user enable "$SERVICE_NAME" 2>/dev/null || warn "could not enable the user service"
    # Restart, so an already running server picks up the freshly installed code.
    systemctl --user restart "$SERVICE_NAME" 2>/dev/null || warn "could not start the user service now"
    ok "Auto-start enabled (systemctl --user status $SERVICE_NAME)"
  else
    systemctl --user disable "$SERVICE_NAME" >/dev/null 2>&1 || true
    ok "Auto-start not enabled (start manually with: wkb run)"
  fi
fi

echo
say "Installation complete."
cat <<EOF

  Start the server       :  wkb run          (shows the pairing QR code)
  Auto-started service   :  wkb pair         (show the QR code again)
  Check environment      :  wkb doctor
  Show status            :  wkb status
  Paired devices         :  wkb devices  /  wkb forget <id|all>
  KDE menu launcher      :  "WiFi Keyboard Bridge"

  $BIN_DIR is added to PATH by default on Fedora; if "wkb" is not found, use
  $BIN_DIR/wkb or log in again.

EOF
if [ "$NEED_RELOGIN" = "1" ]; then
  warn "You were added to the 'input' group: log out and back in before using the keyboard bridge."
fi

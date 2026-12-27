#!/usr/bin/env bash
# WiFi Keyboard Bridge — complete uninstaller.
# Removes the service, launcher, desktop entry, udev rule and all configuration
# (paired devices, TLS certificate, settings). Use --keep-config to preserve
# pairing data.
set -euo pipefail

SERVICE_NAME="wifi-keyboard-bridge.service"
INSTALL_DIR="$HOME/.local/share/wifi-keyboard-bridge"
BIN_DIR="$HOME/.local/bin"
SYSTEMD_DIR="${XDG_CONFIG_HOME:-$HOME/.config}/systemd/user"
DESKTOP_DIR="${XDG_DATA_HOME:-$HOME/.local/share}/applications"
CONFIG_DIR="${WKB_CONFIG_DIR:-${XDG_CONFIG_HOME:-$HOME/.config}/wifi-keyboard-bridge}"
UDEV_RULE="/etc/udev/rules.d/99-wifi-keyboard-bridge.rules"
MODULES_CONF="/etc/modules-load.d/wifi-keyboard-bridge.conf"
KEEP_CONFIG=0

say()  { printf '\033[1;36m==>\033[0m %s\n' "$*"; }
ok()   { printf '\033[1;32m  ✓\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m  !\033[0m %s\n' "$*" >&2; }

for arg in "$@"; do
  case "$arg" in
    --keep-config) KEEP_CONFIG=1 ;;
    -h|--help) echo "Usage: uninstall.sh [--keep-config]"; exit 0 ;;
    *) echo "Unknown option: $arg" >&2; exit 2 ;;
  esac
done

say "Uninstalling WiFi Keyboard Bridge"

systemctl --user disable --now "$SERVICE_NAME" >/dev/null 2>&1 || true
rm -f "$SYSTEMD_DIR/$SERVICE_NAME"
systemctl --user daemon-reload >/dev/null 2>&1 || true
ok "service stopped and removed"

rm -f "$BIN_DIR/wkb"
rm -rf "$INSTALL_DIR"
ok "launcher removed"

rm -f "$DESKTOP_DIR/wifi-keyboard-bridge.desktop"
command -v update-desktop-database >/dev/null 2>&1 && update-desktop-database "$DESKTOP_DIR" >/dev/null 2>&1 || true
ok "desktop launcher removed"

if [ "$KEEP_CONFIG" = "1" ]; then
  ok "configuration kept in $CONFIG_DIR"
else
  rm -rf "$CONFIG_DIR"
  ok "configuration, paired devices and TLS keys removed"
fi

if [ -f "$UDEV_RULE" ] || [ -f "$MODULES_CONF" ]; then
  say "Removing uinput system files (sudo may ask for your password)"
  sudo rm -f "$UDEV_RULE" "$MODULES_CONF" || warn "could not remove system files"
  sudo udevadm control --reload-rules 2>/dev/null || true
  ok "udev rule removed (group membership of 'input' is left unchanged)"
fi

echo
say "WiFi Keyboard Bridge was removed completely."

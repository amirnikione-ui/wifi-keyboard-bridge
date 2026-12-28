#!/usr/bin/env bash
# Builds the tinyasr_cli helper the server runs for voice-to-text:
#   scripts/build-tinyasr-cli.sh <output-path> [tinyasr-src-dir]
#
# The tinyasr crate (https://github.com/dkaraush/tinyasr) is compiled with its
# C API into a static library and linked against scripts/tinyasr_cli.c.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="${1:-$ROOT/dist/tinyasr_cli}"
SRC="${2:-${TINYASR_SRC:-$ROOT/.cache/tinyasr}}"
REPO_URL="https://github.com/dkaraush/tinyasr.git"

command -v cargo >/dev/null 2>&1 || { echo "cargo/rust is required to build tinyasr_cli" >&2; exit 1; }
command -v cc >/dev/null 2>&1 || command -v gcc >/dev/null 2>&1 || { echo "a C compiler is required" >&2; exit 1; }

if [ ! -f "$SRC/Cargo.toml" ]; then
  echo "==> fetching tinyasr into $SRC"
  rm -rf "$SRC"
  mkdir -p "$(dirname "$SRC")"
  if ! git clone --depth 1 "$REPO_URL" "$SRC"; then
    curl -fsSL "https://codeload.github.com/dkaraush/tinyasr/tar.gz/refs/heads/main" | tar -xz -C "$(dirname "$SRC")"
    mv "$(dirname "$SRC")/tinyasr-main" "$SRC"
  fi
fi

echo "==> building libtinyasr.a"
(cd "$SRC" && cargo build --release --features c-api)
LIB="$SRC/target/release/libtinyasr.a"
[ -f "$LIB" ] || { echo "libtinyasr.a was not produced" >&2; exit 1; }

CC="${CC:-$(command -v cc || command -v gcc)}"
mkdir -p "$(dirname "$OUT")"
echo "==> linking $OUT"
"$CC" -O2 -I "$SRC/include" -o "$OUT" "$ROOT/scripts/tinyasr_cli.c" "$LIB" -lm -lpthread -ldl
"$OUT" 2>/dev/null || true
ls -lh "$OUT"

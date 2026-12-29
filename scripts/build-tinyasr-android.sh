#!/usr/bin/env bash
# Cross-compiles the tinyasr engine for Android arm64 and links the JNI bridge
# into android-app/app/src/main/jniLibs/arm64-v8a/libtinyasr_jni.so
#
# Needs: Android NDK (ANDROID_NDK_HOME, or the newest NDK under ~/Android/Sdk/ndk),
# a JDK (JAVA_HOME) and a Rust std for aarch64-linux-android. When the host rustc
# has no such target, point WKB_RUST_SYSROOT at a sysroot that contains it:
#   https://static.rust-lang.org/dist/rust-std-<ver>-aarch64-linux-android.tar.gz
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP="$ROOT/android-app/app/src/main"
SRC="${TINYASR_SRC:-$ROOT/.cache/tinyasr}"
OUT="${1:-$APP/jniLibs/arm64-v8a/libtinyasr_jni.so}"
API_LEVEL="${WKB_ANDROID_API:-26}"

NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [ -z "$NDK" ]; then
  NDK="$(ls -d "${ANDROID_HOME:-$HOME/Android/Sdk}"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
fi
[ -n "$NDK" ] && [ -d "$NDK" ] || { echo "Android NDK not found; set ANDROID_NDK_HOME" >&2; exit 1; }
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
CC="$TOOLCHAIN/aarch64-linux-android${API_LEVEL}-clang"
[ -x "$CC" ] || { echo "NDK clang not found: $CC" >&2; exit 1; }

JAVA_HOME="${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}"
[ -f "$JAVA_HOME/include/jni.h" ] || { echo "jni.h not found under JAVA_HOME=$JAVA_HOME" >&2; exit 1; }

if [ ! -f "$SRC/Cargo.toml" ]; then
  echo "==> fetching tinyasr into $SRC"
  rm -rf "$SRC"
  mkdir -p "$(dirname "$SRC")"
  git clone --depth 1 https://github.com/dkaraush/tinyasr.git "$SRC"
fi

RUSTC_BIN="${WKB_RUSTC:-}"
if [ -n "$RUSTC_BIN" ]; then
  echo "==> using rustc $RUSTC_BIN"
fi

echo "==> building tinyasr for aarch64-linux-android"
(
  cd "$SRC"
  CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC" \
  ${RUSTC_BIN:+RUSTC="$RUSTC_BIN"} \
    cargo build --release --target aarch64-linux-android --features c-api
)
LIB="$SRC/target/aarch64-linux-android/release/libtinyasr.a"
[ -f "$LIB" ] || { echo "libtinyasr.a (android) was not produced" >&2; exit 1; }

echo "==> linking $OUT"
mkdir -p "$(dirname "$OUT")"
"$CC" -shared -fPIC -O2 \
  -I "$SRC/include" \
  -I "$JAVA_HOME/include" -I "$JAVA_HOME/include/linux" \
  -o "$OUT" \
  "$APP/jni/tinyasr_jni.c" "$LIB" \
  -lm -ldl -Wl,--gc-sections
ls -lh "$OUT"

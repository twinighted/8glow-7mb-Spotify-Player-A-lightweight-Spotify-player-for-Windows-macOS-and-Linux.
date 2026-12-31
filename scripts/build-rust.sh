#!/usr/bin/env bash
# Build the Rust core for arm64-v8a (Android) and copy it into the app's jniLibs.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# Use standard toolchain locations. Only fall back to the /tmp toolchain when it exists.
if [ -z "${ANDROID_HOME:-}" ]; then ANDROID_HOME="${ANDROID_SDK_ROOT:-}"; fi
if [ -z "${ANDROID_HOME:-}" ] && [ -d /tmp/android-sdk ]; then ANDROID_HOME=/tmp/android-sdk; fi
if [ -z "${ANDROID_HOME:-}" ]; then echo "ANDROID_HOME is not set" >&2; exit 1; fi
export ANDROID_HOME
if [ -z "${CARGO_HOME:-}" ] && [ -d /tmp/cargo ]; then export CARGO_HOME=/tmp/cargo; fi
if [ -z "${RUSTUP_HOME:-}" ] && [ -d /tmp/rustup ]; then export RUSTUP_HOME=/tmp/rustup; fi
if [ -n "${CARGO_HOME:-}" ]; then export PATH="$CARGO_HOME/bin:$PATH"; fi

NDK_DIR="$(ls -d "$ANDROID_HOME"/ndk/* 2>/dev/null | sort -V | tail -1)"
if [ -z "${NDK_DIR:-}" ]; then
  echo "No Android NDK found in $ANDROID_HOME/ndk" >&2
  exit 1
fi
HOST_TAG="linux-x86_64"
TOOLCHAIN="$NDK_DIR/toolchains/llvm/prebuilt/$HOST_TAG/bin"
API_LEVEL=33
CC_BIN="$TOOLCHAIN/aarch64-linux-android${API_LEVEL}-clang"

export CC_aarch64_linux_android="$CC_BIN"
export CXX_aarch64_linux_android="$TOOLCHAIN/aarch64-linux-android${API_LEVEL}-clang++"
export AR_aarch64_linux_android="$TOOLCHAIN/llvm-ar"
export RANLIB_aarch64_linux_android="$TOOLCHAIN/llvm-ranlib"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC_BIN"
export CFLAGS_aarch64_linux_android="-O2"
# 16 KiB page alignment for newer phones (harmless on 4 KiB pages).
export RUSTFLAGS="${RUSTFLAGS:-} -C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,--icf=safe"

cd "$ROOT/rust"
cargo build --release --target aarch64-linux-android --locked

OUT_DIR="$ROOT/android/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$OUT_DIR"
cp "$ROOT/rust/target/aarch64-linux-android/release/librustify_core.so" "$OUT_DIR/librustify_core.so"
echo "Built $OUT_DIR/librustify_core.so"

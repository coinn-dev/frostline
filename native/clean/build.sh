#!/bin/sh
# Builds libfrostclean.so for watches and phones into shared/jni. Needs Rust and NDK r27: NDK=/path sh build.sh
set -e
cd "$(dirname "$0")"
B="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
export RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$B/aarch64-linux-android30-clang" CC_aarch64_linux_android="$B/aarch64-linux-android30-clang" AR_aarch64_linux_android="$B/llvm-ar"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$B/armv7a-linux-androideabi30-clang" CC_armv7_linux_androideabi="$B/armv7a-linux-androideabi30-clang" AR_armv7_linux_androideabi="$B/llvm-ar"
T="${CARGO_TARGET_DIR:-target}"
cargo build --release --target aarch64-linux-android
cargo build --release --target armv7-linux-androideabi
cp "$T/aarch64-linux-android/release/libfrostclean.so" ../../shared/jni/arm64-v8a/
cp "$T/armv7-linux-androideabi/release/libfrostclean.so" ../../shared/jni/armeabi-v7a/

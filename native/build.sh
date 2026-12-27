#!/bin/sh
# Only needed after changing the native code: rebuilds the libraries both apps carry. Needs CMake and the Android NDK (r27).
#   NDK=/path/to/android-ndk ./build.sh
set -e
cd "$(dirname "$0")"
for abi in arm64-v8a armeabi-v7a; do
  cmake -S . -B "build/$abi" -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" -DANDROID_ABI=$abi -DANDROID_PLATFORM=29 -DCMAKE_BUILD_TYPE=Release > /dev/null
  cmake --build "build/$abi" -j --target frostvoice > /dev/null
  mkdir -p "../shared/jni/$abi"
  "$NDK"/toolchains/llvm/prebuilt/*/bin/llvm-strip -o "../shared/jni/$abi/libfrostvoice.so" "build/$abi/libfrostvoice.so"
done
ls -l ../shared/jni/*/

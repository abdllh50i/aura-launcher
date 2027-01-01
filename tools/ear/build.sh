#!/bin/sh
# The ear for the app: sh build.sh <ndk> -> ../../app/src/main/jniLibs/<abi>/libaura-ear.so, and the test program in build/<abi>/ear_main.
set -e
cd "$(dirname "$0")"
BIN=$(ls -d "$1"/toolchains/llvm/prebuilt/*/bin | head -1)
OPT="-O3 -ffast-math -fno-finite-math-only -std=c11 -Wall -Wextra -fPIC -fvisibility=hidden -ffile-prefix-map=$(pwd)=."
make() { # <abi> <target> <flags>
    OUT=../../app/src/main/jniLibs/$1
    mkdir -p build/$1 "$OUT"
    "$BIN/clang" --target=$2 $OPT $3 -shared -Wl,-soname,libaura-ear.so -Wl,--gc-sections -Wl,-z,max-page-size=16384 -Wl,-s -Wl,--build-id=none ear.c ear_jni.c -lm -o "$OUT/libaura-ear.so"
    "$BIN/clang" --target=$2 $OPT $3 -pie ear.c ear_main.c -lm -o build/$1/ear_main
    ls -l "$OUT/libaura-ear.so"
}
make armeabi-v7a armv7a-linux-androideabi26 "-march=armv7-a -mfpu=neon-vfpv4 -mfloat-abi=softfp -mtune=cortex-a53"
make x86_64 x86_64-linux-android26 "-msse4.2"

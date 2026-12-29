#!/bin/sh
# Builds the core for every kind of processor, or only for the named ones: build-core.sh arm64-v8a
set -eu
cd "$(dirname "$0")"
sdk=${ANDROID_HOME:-$HOME/Library/Android/sdk}
ndk=${ANDROID_NDK_HOME:-$(ls -d "$sdk"/ndk/* | sort -V | tail -1)}
tools=$(echo "$ndk"/toolchains/llvm/prebuilt/*/bin)
[ $# -gt 0 ] || set -- arm64-v8a armeabi-v7a x86_64
for abi; do
    case $abi in
        arm64-v8a) arch=arm64 target=aarch64-linux-android ;;
        armeabi-v7a) arch=arm target=armv7a-linux-androideabi ;;
        x86_64) arch=amd64 target=x86_64-linux-android ;;
        *) echo "unknown: $abi" >&2 && exit 1 ;;
    esac
    out=$PWD/app/src/main/jniLibs/$abi
    mkdir -p "$out"
    (cd ../core && CGO_ENABLED=1 GOOS=android GOARCH=$arch GOARM=7 CC="$tools/${target}26-clang" go build -trimpath -buildvcs=false \
        -buildmode=c-shared -ldflags="-s -w -buildid= -extldflags=-Wl,-z,max-page-size=16384,--build-id=none" -o "$out/libcore.so" ./android)
    rm -f "$out/libcore.h"
    echo "$abi"
done

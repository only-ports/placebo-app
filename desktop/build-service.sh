#!/bin/sh
# Builds the service with the core for this computer, or for the named systems: build-service.sh windows-x64 linux-arm64
set -eu
cd "$(dirname "$0")"
version=$(sed -n 's/^placebo.version=//p' ../gradle.properties)
if [ $# -eq 0 ]; then
    case $(uname -s) in Darwin) os=macos ;; Linux) os=linux ;; *) os=windows ;; esac
    case $(uname -m) in arm64 | aarch64) arch=arm64 ;; *) arch=x64 ;; esac
    set -- "$os-$arch"
fi
for name; do
    case $name in
        macos-*) os=darwin end= ;;
        linux-*) os=linux end= ;;
        windows-*) os=windows end=.exe ;;
        *) echo "unknown: $name" >&2 && exit 1 ;;
    esac
    case $name in *-arm64) arch=arm64 ;; *-x64) arch=amd64 ;; *) echo "unknown: $name" >&2 && exit 1 ;; esac
    out=$PWD/build/service/$name
    mkdir -p "$out"
    (cd ../core && CGO_ENABLED=0 GOOS=$os GOARCH=$arch go build -trimpath -buildvcs=false -ldflags="-s -w -buildid= -X main.version=$version" -o "$out/placebo-service$end" ./service)
    echo "$name"
done

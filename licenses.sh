#!/bin/sh
# Collects the licenses of everything inside of the app, which shows them: licenses.sh android, or licenses.sh desktop.
set -eu
cd "$(dirname "$0")"
case ${1:-} in
    android) out=$PWD/android/app/src/main/assets/licenses.txt ;;
    desktop) out=$PWD/desktop/build/licenses/licenses.txt ;;
    *) echo "licenses.sh android|desktop" >&2 && exit 1 ;;
esac
mkdir -p "$(dirname "$out")"
# The modules that are in the program, for every system that it is built for.
modules() {
    if [ "$1" = android ]; then
        GOOS=android GOARCH=arm64 CGO_ENABLED=1 list ./android
    else
        for os in darwin linux windows; do GOOS=$os GOARCH=arm64 CGO_ENABLED=0 list ./service; done
    fi | sort -u
}
list() { go list -deps -f '{{with .Module}}{{if not .Main}}{{.Path}} {{.Version}} {{.Dir}}{{end}}{{end}}' "$1"; }
{
    printf 'Placebo is free software under the GNU General Public License, version 3, with a permission for app stores.\n'
    cat LICENSE
    printf '\n\f\nGeist and Geist Mono, the fonts\n\n'
    cat licenses/geist.txt
    printf '\n\f\nLucide, the icons\n\n'
    cat licenses/lucide.txt
    if [ "$1" = android ]; then
        printf '\n\f\nAndroidX, Compose, CameraX, Kotlin and ZXing\n\n'
        cat licenses/apache.txt
    else
        printf '\n\f\nCompose, AndroidX and Kotlin\n\n'
        cat licenses/apache.txt
        printf '\n\f\nSkia, which draws the window\n\n'
        cat licenses/skia.txt
    fi
    cd core
    modules "$1" | while read -r path version dir; do
        [ -n "$dir" ] || { dir=$version version=; } # a neighbor folder has no version
        printf '\n\f\n%s %s\n\n' "$path" "$version"
        cat "$(find "$dir" -maxdepth 1 -type f \( -iname 'licen[sc]e*' -o -iname 'copying*' \) | sort | head -1)" || exit 1
        find "$dir/internal" -mindepth 2 -maxdepth 2 -name LICENSE 2>/dev/null | sort | while read -r inside; do # code of others in it
            printf '\n\f\n%s, inside of %s\n\n' "$(basename "$(dirname "$inside")")" "$path"
            cat "$inside"
        done
    done
    printf '\n\f\nGo\n\n'
    cat "$(go env GOROOT)/LICENSE" 2>/dev/null || cat "$(go env GOROOT)/../LICENSE"
} > "$out"
grep -c "$(printf '\f')" "$out"

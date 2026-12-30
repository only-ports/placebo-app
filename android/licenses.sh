#!/bin/sh
# Collects the licenses of everything inside of the app into assets/licenses.txt, which the app shows.
set -eu
cd "$(dirname "$0")"
out=$PWD/app/src/main/assets/licenses.txt
mkdir -p "$(dirname "$out")"
{
    printf 'Placebo is free software under the GNU General Public License, version 3, with a permission for app stores.\n'
    cat ../LICENSE
    printf '\n\f\nGeist and Geist Mono, the fonts\n\n'
    cat licenses/geist.txt
    printf '\n\f\nLucide, the icons\n\n'
    cat licenses/lucide.txt
    printf '\n\f\nAndroidX, Compose, CameraX, Kotlin and ZXing\n\n'
    cat licenses/apache.txt
    cd ../core
    GOOS=android GOARCH=arm64 CGO_ENABLED=1 go list -deps -f '{{with .Module}}{{if not .Main}}{{.Path}} {{.Version}} {{.Dir}}{{end}}{{end}}' ./android | sort -u |
        while read -r path version dir; do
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

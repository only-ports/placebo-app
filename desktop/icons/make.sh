#!/bin/sh
# Draws the icons of the program from placebo.svg. Needs macOS and ImageMagick, the results are kept in git.
set -eu
cd "$(dirname "$0")"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
magick -background none -density 288 placebo.svg -resize 1024x1024 "$tmp/1024.png"
set="$tmp/placebo.iconset"
mkdir "$set"
for size in 16 32 128 256 512; do
    magick "$tmp/1024.png" -resize ${size}x$size "$set/icon_${size}x$size.png"
    magick "$tmp/1024.png" -resize $((size * 2))x$((size * 2)) "$set/icon_${size}x$size@2x.png"
done
iconutil -c icns -o placebo.icns "$set"
magick "$tmp/1024.png" -define icon:auto-resize=256,128,64,48,32,16 placebo.ico
magick "$tmp/1024.png" -resize 512x512 -strip placebo.png

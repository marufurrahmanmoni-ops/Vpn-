#!/bin/sh
# Builds magisk/fgv_tweaks into a flashable zip: apk-style layout, files at zip root.
# Usage: sh tools/build-magisk-module.sh   -> writes apk/fgv_tweaks-<version>.zip
set -e
cd "$(dirname "$0")/.."
SRC=magisk/fgv_tweaks
VER=$(sed -n 's/^version=//p' "$SRC/module.prop")
OUT="apk/fgv_tweaks-$VER.zip"
rm -f "$OUT"
( cd "$SRC" && zip -qr "../../$OUT" . -x '*.DS_Store' )
echo "Built $OUT"
unzip -l "$OUT"

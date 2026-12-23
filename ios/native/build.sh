#!/bin/sh
set -eu
HERE="$(CDPATH= cd -- "$(dirname "$0")" && pwd)"
ROOT="$(CDPATH= cd -- "$HERE/../.." && pwd)"
SDK="${1:-iphonesimulator}"
python3 "$HERE/jni_bridge.py" "$ROOT" >/dev/null
OUT="${AM_IOS_OUT:-$ROOT/ios/build/native}/$SDK"
SKIA_DIR="$(cd "$ROOT/third_party/skia" && pwd -P)"
SKIA_LIBS="${AM_SKIA_LIBS:?set AM_SKIA_LIBS to the Skia out folder for $SDK}"
[ -f "$SKIA_LIBS/libpathops.a" ] || xcrun libtool -static -o "$SKIA_LIBS/libpathops.a" "$SKIA_LIBS"/obj/src/pathops/*.o
cmake -S "$HERE" -B "$OUT" -G Ninja -DCMAKE_SYSTEM_NAME=iOS -DCMAKE_OSX_SYSROOT="$SDK" -DCMAKE_OSX_ARCHITECTURES=arm64 \
    -DCMAKE_OSX_DEPLOYMENT_TARGET=17.0 -DCMAKE_BUILD_TYPE=Release -DSKIA="$SKIA_DIR" -DSKIA_LIBS="$SKIA_LIBS" >/dev/null
cmake --build "$OUT" --parallel "${AM_JOBS:-4}"

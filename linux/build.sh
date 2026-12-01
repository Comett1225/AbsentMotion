#!/bin/sh
set -eu
ROOT="$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)"
cmake -S "$ROOT/pc/native" -B "$ROOT/pc/build/native-linux" -G Ninja -DCMAKE_BUILD_TYPE=None ${FFAMP_DEPS:+"-DFFAMP_DEPS=$FFAMP_DEPS"} ${SKIA_LIBS:+"-DSKIA_LIBS=$SKIA_LIBS"} >/dev/null
cmake --build "$ROOT/pc/build/native-linux" --parallel "$(nproc)"

#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
. tools/env.sh
out=android/build/hostjs
mkdir -p "$out"
case "$(uname -s)" in Darwin) os=darwin; lib=libamtool.dylib ;; *) os=linux; lib=libamtool.so ;; esac
clang -std=c11 -O2 -fPIC -funsigned-char -w -DNDEBUG -DQUICKJS_NG_BUILD -D_GNU_SOURCE -c third_party/quickjs/quickjs-amalgam.c -o "$out/quickjs.o"
clang -std=c11 -O2 -shared -fPIC -funsigned-char -Wall -Wextra -Werror -Wno-unused-parameter -DAM_TOOL_LEAKS -DQUICKJS_NG_BUILD -D_GNU_SOURCE -Ithird_party/quickjs -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/$os" \
    shared/cpp/tool_core.c shared/cpp/tool_jni.c shared/cpp/tool_wasm.c "$out/quickjs.o" -lm -o "$out/$lib"
[ "${1:-}" = "--lib" ] && exit 0
./gradlew :app:testFossDebugUnitTest --tests 'app.absentmotion.tools.custom.*' --rerun -q

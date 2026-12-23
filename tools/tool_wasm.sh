#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
. tools/env.sh
out=android/build/hosttoolwasm
mods=testdata/wasm
mkdir -p "$out"
bin=""
for root in "${ANDROID_NDK:-}" "${ANDROID_NDK_HOME:-}" "${SDK_ROOT:-}"/ndk/*; do
    for candidate in "$root"/toolchains/llvm/prebuilt/*/bin; do
        if [ -x "$candidate/clang" ] && [ -x "$candidate/wasm-ld" ]; then bin="$candidate"; fi
    done
done
if [ -n "$bin" ]; then
    for src in "$mods"/*.c; do
        name=$(basename "$src" .c)
        extra=""
        case "$name" in
            simd) extra="-msimd128" ;;
            multivalue) extra="-Xclang -target-abi -Xclang experimental-mv" ;;
        esac
        "$bin/clang" --target=wasm32 -O2 -nostdlib -fno-builtin $extra -Wl,--no-entry -Wl,--export-dynamic \
            -Wl,--allow-undefined -Wl,--strip-all -o "$mods/$name.wasm" "$src"
    done
else
    echo "no wasm toolchain found, using the committed test modules"
fi
warn="-std=c11 -Wall -Wextra -Werror -Wno-unused-parameter"
san="-fsanitize=address,undefined -fno-sanitize-recover=all"
printf 'int main(void){return 0;}' | clang -x c - $san -o "$out/sancheck" 2>/dev/null || { san="-fsanitize=undefined -fsanitize-trap=undefined"; echo "no AddressSanitizer runtime here, testing with undefined-behaviour traps only"; }
qjs="$out/quickjs-$(printf %s "$san" | cksum | cut -d' ' -f1).o"
clang $warn -Ithird_party/quickjs -c shared/cpp/tool_wasm.c -o "$out/tool_wasm.o"
if [ ! -f "$qjs" ] || [ third_party/quickjs/quickjs-amalgam.c -nt "$qjs" ]; then
    clang -O1 -g $san -DQUICKJS_NG_BUILD -D_GNU_SOURCE -funsigned-char -w \
        -c third_party/quickjs/quickjs-amalgam.c -o "$qjs"
fi
clang $warn -O1 -g -ffp-contract=off $san -fno-omit-frame-pointer \
    -Ithird_party/quickjs -Ishared/cpp tools/tool_wasm_test.c "$qjs" -lm -o "$out/tool_wasm_test"
ASAN_OPTIONS=detect_stack_use_after_return=1 UBSAN_OPTIONS=print_stacktrace=1:halt_on_error=1 "$out/tool_wasm_test" "$mods" "${ROUNDS:-20000}"

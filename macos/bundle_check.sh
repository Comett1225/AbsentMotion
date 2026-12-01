#!/bin/sh
set -eu
ROOT="$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)"
APP="${1:?usage: macos/bundle_check.sh <AbsentMotion.app> [gradle test arguments]}"
shift
RES="$APP/Contents/app/resources"
LIB="$RES/libamdesktop.dylib"
fail() { echo "$*" >&2; exit 1; }
found="$(find "$APP" \( -iname 'ffmpeg*' -o -iname 'ffprobe*' -o -name 'libav*' -o -name 'libswscale*' -o -name 'libswresample*' \) -print)"
[ -z "$found" ] || fail "FFmpeg is in the app: $found"
linked="$(find "$APP" -type f \( -name '*.dylib' -o -perm -u+x \) -print | while IFS= read -r file; do
    if otool -L "$file" 2>/dev/null | sed 1d | grep -q -E 'lib(avformat|avcodec|avutil|avdevice|avfilter|swscale|swresample)\.'; then echo "$file"; fi
done)"
[ -z "$linked" ] || fail "these link FFmpeg: $linked"
for symbol in media_FfampNative_probe pc_engine_DesktopNative_ffampVideoOpen; do
    nm -gU "$LIB" | grep -q "_Java_app_absentmotion_$symbol\$" || fail "libamdesktop.dylib has no $symbol"
done
echo "no FFmpeg in the app, libamdesktop.dylib carries FFamp"
ARCH="$(lipo -archs "$LIB")"
[ "$ARCH" = x86_64 ] && ARCH=x64
cd "$ROOT/pc"
./gradlew -Ptarget=macos-$ARCH test -x nativeBuild --tests 'app.absentmotion.media.*' "$@"

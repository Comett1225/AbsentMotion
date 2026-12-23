#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
root=$(pwd)
log=$(mktemp)
trap 'rm -f "$log"' EXIT
gradle() {
    dir=$1
    shift
    if [ -n "${GRADLE_WRAPPER:-}" ]; then $GRADLE_WRAPPER "$dir" "$@"; else (cd "$dir" && ./gradlew "$@"); fi
}
refused() {
    if gradle "$@" > "$log" 2>&1; then
        echo "FAIL: allowed with verification off: $*"
        exit 1
    fi
    grep -q "toolVerificationOff is for" "$log" || { echo "FAIL: refused for another reason: $*"; tail -20 "$log"; exit 1; }
    echo "ok: refused $*"
}
refused "$root" -PtoolVerificationOff=true :app:assembleFossRelease --dry-run
refused "$root" -PtoolVerificationOff=true :app:bundleFossRelease --dry-run
refused "$root" -PtoolVerificationOff=true :app:assembleCompatRelease --dry-run
refused "$root" -PtoolVerificationOff=true assemble --dry-run
refused "$root/pc" -PtoolVerificationOff=true createDistributable --dry-run
refused "$root/pc" -PtoolVerificationOff=true packageAmpack --dry-run
gradle "$root" -PtoolVerificationOff=true :app:assembleFossDebug --dry-run > "$log" 2>&1 || { echo "FAIL: the developer build was refused"; tail -20 "$log"; exit 1; }
echo "ok: developer build allowed"
gradle "$root" -q -PtoolVerificationOff=true :app:generateFossDebugBuildConfig
grep -q "TOOL_VERIFY_OFF = true" android/build/generated/source/buildConfig/foss/debug/app/absentmotion/BuildConfig.java || { echo "FAIL: the developer build keeps verification on"; exit 1; }
gradle "$root" -q :app:generateFossReleaseBuildConfig :app:generateFossDebugBuildConfig
grep -q "TOOL_VERIFY_OFF = false" android/build/generated/source/buildConfig/foss/release/app/absentmotion/BuildConfig.java || { echo "FAIL: release BuildConfig"; exit 1; }
grep -q "TOOL_VERIFY_OFF = false" android/build/generated/source/buildConfig/foss/debug/app/absentmotion/BuildConfig.java || { echo "FAIL: debug BuildConfig without the switch"; exit 1; }
echo "ok: release and normal debug builds check tool signatures"
grep -q "TESTER = false" android/build/generated/source/buildConfig/foss/release/app/absentmotion/BuildConfig.java || { echo "FAIL: release BuildConfig is a tester build"; exit 1; }
gradle "$root" -q -PtesterBuild=true :app:generateFossReleaseBuildConfig
b=android/build/generated/source/buildConfig/foss/release/app/absentmotion/BuildConfig.java
grep -q "TOOL_VERIFY_OFF = true" "$b" && grep -q "TESTER = true" "$b" && grep -q '"app.absentmotion.tester"' "$b" || { echo "FAIL: tester release BuildConfig"; exit 1; }
gradle "$root" -q :app:generateFossReleaseBuildConfig
grep -q "TESTER = false" "$b" && grep -q '"app.absentmotion"' "$b" || { echo "FAIL: release BuildConfig after a tester build"; exit 1; }
echo "ok: tester builds are a separate app with verification off"

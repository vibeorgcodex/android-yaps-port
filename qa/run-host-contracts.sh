#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
if [ -z "${YAPS_ANDROID_TOOLCHAIN:-}" ]; then
    toolchain="$PWD/.android/toolchain"
    if [ ! -x "$toolchain/gradle-8.13/bin/gradle" ] && [ -x /workspace/.android-yaps-toolchain/gradle-8.13/bin/gradle ]; then
        toolchain=/workspace/.android-yaps-toolchain
    fi
    if [ -x "$toolchain/gradle-8.13/bin/gradle" ]; then
        export YAPS_ANDROID_TOOLCHAIN="$toolchain"
    fi
fi
if [ -n "${YAPS_ANDROID_TOOLCHAIN:-}" ]; then
    exec ./scripts/gradle-android-linux.sh --max-workers=2 "$@"
fi
exec ./gradlew --no-daemon --max-workers=2 "$@"

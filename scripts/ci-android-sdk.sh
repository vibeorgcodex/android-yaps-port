#!/usr/bin/env bash
set -euo pipefail

sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}
sdk_manager="$sdk/cmdline-tools/latest/bin/sdkmanager"
if [[ ! -x "$sdk_manager" ]]; then
    sdk_manager="$(find "$sdk/cmdline-tools" -type f -path '*/bin/sdkmanager' -print | sort -V | tail -n 1)"
fi
test -x "$sdk_manager"
printf '%s\n' "$(dirname "$sdk_manager")" "$sdk/platform-tools" >> "$GITHUB_PATH"
printf 'ANDROID_HOME=%s\nANDROID_SDK_ROOT=%s\n' "$sdk" "$sdk" >> "$GITHUB_ENV"

if [[ ! -f "$sdk/platforms/android-36/android.jar" || ! -x "$sdk/build-tools/36.0.0/aapt2" ]]; then
    "$sdk_manager" --sdk_root="$sdk" 'platforms;android-36' 'build-tools;36.0.0'
fi

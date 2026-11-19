#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "$0")/.." && pwd)"
toolchain="${YAPS_ANDROID_TOOLCHAIN:-$repo_root/.android/toolchain}"
if [[ "$(uname -s)" != Linux || "$(uname -m)" != x86_64 ]]; then
    echo 'This installer is for Linux x86_64. Use Android Studio and ./gradlew on other systems.' >&2
    exit 1
fi

mkdir -p "$toolchain/sdk/platforms" "$toolchain/sdk/build-tools"
temp_dir="$(mktemp -d)"
trap 'rm -rf "$temp_dir"' EXIT

download() {
    local url="$1"
    local destination="$2"
    local digest="$3"
    local verifier="$4"
    curl --fail --location --silent --show-error --retry 2 "$url" --output "$destination"
    printf '%s  %s\n' "$digest" "$destination" | "$verifier" -c -
}

android_repo=https://dl.google.com/android/repository
if [[ ! -f "$toolchain/sdk/platforms/android-36/android.jar" ]]; then
    download "$android_repo/platform-36_r02.zip" "$temp_dir/platform.zip" \
        2c1a80dd4d9f7d0e6dd336ec603d9b5c55a6f576 sha1sum
    unzip -q "$temp_dir/platform.zip" -d "$temp_dir/platform"
    mv "$temp_dir/platform/android-36" "$toolchain/sdk/platforms/android-36"
fi

if [[ ! -x "$toolchain/sdk/build-tools/36.0.0/aapt2" ]]; then
    download "$android_repo/build-tools_r36_linux.zip" "$temp_dir/build-tools.zip" \
        b0b6376977657e8ad9b969bacf4093601da2c6fb sha1sum
    unzip -q "$temp_dir/build-tools.zip" -d "$temp_dir/build-tools"
    mv "$temp_dir/build-tools/android-16" "$toolchain/sdk/build-tools/36.0.0"
fi

if [[ ! -x "$toolchain/sdk/platform-tools/adb" ]]; then
    download "$android_repo/platform-tools_r37.0.1-linux.zip" "$temp_dir/platform-tools.zip" \
        477254aa5f903c15cf51001717bdf347fb6b53e0 sha1sum
    unzip -q "$temp_dir/platform-tools.zip" -d "$temp_dir/platform-tools"
    mv "$temp_dir/platform-tools/platform-tools" "$toolchain/sdk/platform-tools"
fi

if [[ ! -x "$toolchain/jdk-21.0.13.1+2/bin/javac" ]]; then
    download 'https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13.1%2B2/OpenJDK21U-jdk_x64_linux_hotspot_21.0.13.1_2.tar.gz' \
        "$temp_dir/jdk.tar.gz" bb8a93f9ae6e7a693b2b721e85dbeff26ae1a77447985a8d7afcdd9c7cf6222e sha256sum
    tar -xzf "$temp_dir/jdk.tar.gz" -C "$temp_dir"
    mv "$temp_dir/jdk-21.0.13.1+2" "$toolchain/"
fi

if [[ ! -x "$toolchain/gradle-8.13/bin/gradle" ]]; then
    download https://downloads.gradle.org/distributions/gradle-8.13-bin.zip "$temp_dir/gradle.zip" \
        20f1b1176237254a6fc204d8434196fa11a4cfb387567519c61556e8710aed78 sha256sum
    unzip -q "$temp_dir/gradle.zip" -d "$temp_dir"
    mv "$temp_dir/gradle-8.13" "$toolchain/"
fi

printf 'Android toolchain installed at %s\n' "$toolchain"

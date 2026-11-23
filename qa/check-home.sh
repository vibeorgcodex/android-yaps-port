#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
toolchain="${YAPS_ANDROID_TOOLCHAIN:-$PWD/.android/toolchain}"
if [ -z "${YAPS_ANDROID_TOOLCHAIN:-}" ] && [ ! -x "$toolchain/jdk-21.0.13.1+2/bin/javac" ] && [ -x /workspace/.android-yaps-toolchain/jdk-21.0.13.1+2/bin/javac ]; then
    toolchain=/workspace/.android-yaps-toolchain
fi
java_home="${JAVA_HOME:-$toolchain/jdk-21.0.13.1+2}"
if [ -x "$java_home/bin/javac" ]; then
    javac="$java_home/bin/javac"
    java="$java_home/bin/java"
else
    javac=javac
    java=java
fi
build_dir=$(mktemp -d)
trap 'rm -rf "$build_dir"' EXIT HUP INT TERM
"${JAVAC:-$javac}" -d "$build_dir" app/src/main/java/org/vibeorg/yaps/HomePolicy.java qa/HomeParity.java
"${JAVA:-$java}" -cp "$build_dir" org.vibeorg.yaps.HomeParity
python3 qa/check-mix-content.py

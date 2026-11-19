#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "$0")/.." && pwd)"
toolchain="${YAPS_ANDROID_TOOLCHAIN:-$repo_root/.android/toolchain}"
export ANDROID_HOME="$toolchain/sdk"
export ANDROID_USER_HOME="$toolchain/android-home"
export GRADLE_USER_HOME="$toolchain/gradle-cache"
export JAVA_HOME="$toolchain/jdk-21.0.13.1+2"
mkdir -p "$ANDROID_USER_HOME"

if [[ ! -x "$JAVA_HOME/bin/javac" || ! -x "$toolchain/gradle-8.13/bin/gradle" ]]; then
    echo 'Run scripts/setup-android-linux.sh first.' >&2
    exit 1
fi

if [[ $# -eq 0 ]]; then
    set -- :app:assembleRelease
fi

# Use system trust when a managed proxy has added its CA to Debian's JDK truststore.
if [[ -r /etc/ssl/certs/java/cacerts ]]; then
    set -- -Djavax.net.ssl.trustStore=/etc/ssl/certs/java/cacerts "$@"
fi
if [[ -n "${HTTPS_PROXY:-${https_proxy:-}}" || -n "${HTTP_PROXY:-${http_proxy:-}}" ]]; then
    mapfile -t proxy_args < <(python3 - <<'PY'
import os
from urllib.parse import urlsplit

for scheme in ("http", "https"):
    proxy = os.environ.get(scheme.upper() + "_PROXY") or os.environ.get(scheme + "_proxy")
    if not proxy:
        continue
    address = urlsplit(proxy)
    if address.hostname and address.username is None:
        print(f"-D{scheme}.proxyHost={address.hostname}")
        print(f"-D{scheme}.proxyPort={address.port or 80}")
PY
    )
    set -- "${proxy_args[@]}" "$@"
fi

exec "$toolchain/gradle-8.13/bin/gradle" --no-daemon --project-dir "$repo_root" "$@"

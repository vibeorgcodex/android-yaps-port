"""Select the owner's Android toolchain when an APK build is requested."""
import os
from pathlib import Path
import subprocess
import sys


def build_environment(repo, env):
    env = dict(env)
    if any(env.get(name) for name in ("YAPS_ANDROID_TOOLCHAIN", "ANDROID_HOME", "ANDROID_SDK_ROOT")):
        return env
    managed = Path("/workspace/.android-yaps-toolchain")
    if (managed / "gradle-8.13/bin/gradle").is_file():
        env["YAPS_ANDROID_TOOLCHAIN"] = str(managed)
        return env
    if not sys.platform.startswith("linux") or os.uname().machine != "x86_64":
        raise ValueError("Configure JDK 21 and Android SDK 36, or use Linux x86_64 / WSL2")
    cache = Path(env.get("XDG_CACHE_HOME", Path.home() / ".cache")) / "yaps-android-toolchain"
    env["YAPS_ANDROID_TOOLCHAIN"] = str(cache)
    subprocess.run([repo / "scripts/setup-android-linux.sh"], cwd=repo, env=env, check=True,
                   stdout=sys.stderr)
    return env

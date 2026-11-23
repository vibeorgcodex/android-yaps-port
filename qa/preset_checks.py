"""Release APK and Android UI checks shared by fresh-install and update scenarios."""
import hashlib
import io
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import time
from xml.etree import ElementTree

from PIL import Image

from android_views import PACKAGE


PRESETS = {"standard": PACKAGE, "demo-plus": PACKAGE + ".demo.plus", "demo-likes": PACKAGE + ".demo.likes"}
SEGMENTS = {"❌➕", "👎🏻👍"}
ACTIONS = {"Наполнить ПП", "Очистить ПП", "Наполнить Моё", "Очистить Моё", "Выйти из деморежима"}
FULL_TABS = {"Макет", "Контент", "Общее"}


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def package_tool(adb, override):
    if override:
        return override
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    root = Path(sdk) if sdk else Path(shutil.which(adb) or adb).resolve().parent.parent
    candidates = sorted(root.glob("build-tools/*/aapt2"))
    if candidates:
        return str(candidates[-1])
    if shutil.which("aapt2"):
        return "aapt2"
    raise RuntimeError("Set --aapt2 or ANDROID_HOME to verify the package IDs before installation.")


def state(device, user):
    output = device.shell("dumpsys", "package", device.package)
    line = re.search(rf"^\s*User {user}:.*\binstalled=true\b.*$", output, re.M)
    return line[0].strip() if line else ""


def installed_digest(device, user):
    lines = device.shell("pm", "path", "--user", user, device.package).splitlines()
    base = next((line[8:] for line in lines if line.startswith("package:") and line.endswith("/base.apk")), None)
    if not base:
        raise RuntimeError(f"Could not locate installed {device.package}.")
    with tempfile.TemporaryDirectory() as directory:
        apk = Path(directory) / "base.apk"
        device.run("pull", base, apk, timeout=120)
        return digest(apk)


def ui(device, condition, description, timeout=90):
    deadline = time.monotonic() + timeout
    nodes = []
    last_error = ""
    while time.monotonic() < deadline:
        try:
            nodes = device.dump()
            if condition(nodes):
                return nodes
        except (subprocess.SubprocessError, ElementTree.ParseError) as error:
            last_error = str(error)
            time.sleep(.4)
    observed = sorted(labels(nodes)) or last_error or "empty accessibility tree"
    raise AssertionError(f"{description}. Last observation: {observed}")


def labels(nodes):
    return {value for node in nodes for value in (node.get("text"), node.get("content-desc")) if value}


def button(nodes, label):
    return next((node for node in nodes if label in (node.get("content-desc"), node.get("text"))
                 and node.get("clickable") == "true"), None)


def tap(device, label):
    nodes = ui(device, lambda tree: button(tree, label) is not None, f"Missing button {label}")
    device.tap_node(button(nodes, label))


def screenshot(device, folder, name):
    target = folder / (name + ".png")
    error = None
    for _ in range(2):
        try:
            png = subprocess.check_output(device.prefix + ["exec-out", "screencap", "-p"], timeout=100)
            with Image.open(io.BytesIO(png)) as image:
                if image.format != "PNG":
                    raise ValueError("expected PNG")
                image.verify()
            target.write_bytes(png)
            return
        except (OSError, ValueError, subprocess.SubprocessError) as failure:
            error = failure
    raise AssertionError(f"Could not save complete screenshot {target}: {error}")

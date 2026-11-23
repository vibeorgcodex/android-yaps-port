#!/usr/bin/env python3
"""Verify each release preset via its regular Android launcher and accessibility tree."""
import argparse
import hashlib
import json
import io
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
from xml.etree import ElementTree

from PIL import Image, ImageStat

from android_smoke import Device, bounds
from android_views import PACKAGE, parse_views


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
                if image.format != "PNG": raise ValueError("expected PNG")
                image.verify()
            target.write_bytes(png)
            return
        except (OSError, ValueError, subprocess.SubprocessError) as failure:
            error = failure
    raise AssertionError(f"Could not save complete screenshot {target}: {error}")


def session(device, preset, folder, user, result):
    intent = ("-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER")
    resolved = device.shell("cmd", "package", "resolve-activity", "--brief", "--user", user, *intent, device.package)
    component = resolved.splitlines()[-1] if resolved else ""
    if not component.startswith(device.package + "/"):
        raise AssertionError(f"No launcher activity in {device.package}: {resolved}")
    result["launcher_component"] = component
    command = device.shell("am", "start", "--user", user, "-W", *intent, "-n", component)
    launch_status = re.search(r"^Status: (ok|timeout)$", command, re.M)
    if not launch_status:
        raise AssertionError(command)
    result["activity_manager_status"] = launch_status[1]
    wait = re.search(r"^WaitTime: (\d+)$", command, re.M)
    if wait:
        result["launcher_wait_ms"] = int(wait[1])
    demo = preset != "standard"
    ui(device, lambda tree: button(tree, "Люмен, меню разработчика") is not None, "Home not ready")
    hierarchy = device.run("shell", "dumpsys", "activity", "top", timeout=65)
    home = parse_views(hierarchy, device.package)
    if not {"home_lumen", "promo_pager", "search_button"}.issubset(home):
        raise AssertionError(f"Expected Home and feed for {device.package}, measured {sorted(home)}")
    recent = {"recent_first_art", "recent_row"} & set(home)
    if recent != (set() if demo else {"recent_row", "recent_first_art"}):
        raise AssertionError(f"Unexpected recently consumed carousel on {preset}: {sorted(recent)}")
    if "mini_player" in home:
        raise AssertionError("A new installation must have a full-width search without a cached music player")
    result["home_recent_carousel"] = bool(recent)
    screenshot(device, folder, "home")
    tap(device, "Профиль")
    profile = "Пользователь" if demo else "Джет Ли Виноградов"
    ui(device, lambda tree: profile in labels(tree) and "Настройки" in labels(tree), "Profile name and settings")
    result["profile"] = profile
    screenshot(device, folder, "profile")
    device.shell("input", "keyevent", "KEYCODE_BACK")
    tap(device, "Люмен, меню разработчика")
    nodes = ui(device, lambda tree: "Девменю" in labels(tree) and
               bool({"Развернуть девменю", "Свернуть девменю"} & labels(tree)), "Developer menu")
    if button(nodes, "Развернуть девменю") is not None:
        device.tap_node(button(nodes, "Развернуть девменю"))
    if demo:
        nodes = ui(device, lambda tree: all(button(tree, name) is not None for name in ACTIONS | SEGMENTS), "Demo menu actions")
        # Navigation chrome, the detent handle and “Close” are outside the content controls.
        actions = {(node.get("content-desc") or node.get("text")) for node in nodes
                   if node.get("clickable") == "true" and (node.get("text") or node.get("content-desc"))}
        actions -= {"Свернуть девменю", "Развернуть девменю", "Закрыть"}
        if actions != ACTIONS | SEGMENTS or labels(nodes) & FULL_TABS:
            raise AssertionError(f"Unexpected demo menu controls: {sorted(actions)}")
        selected = {name for name in SEGMENTS if button(nodes, name).get("selected") == "true"}
        expected = "❌➕" if preset == "demo-plus" else "👎🏻👍"
        if selected != {expected}:
            raise AssertionError(f"{preset} selected {sorted(selected)}, expected {expected}")
        result.update(menu_actions=sorted(actions), selected_reactions=expected)
    else:
        nodes = ui(device, lambda tree: FULL_TABS <= labels(tree) and "Стандарт ПП" in labels(tree), "Full normal developer menu")
        if SEGMENTS & labels(nodes) or "Выйти из деморежима" in labels(nodes):
            raise AssertionError("The standard profile opened demo controls")
        for label in ("Макет", "Стандарт ПП"):
            if button(nodes, label) is None or button(nodes, label).get("selected") != "true":
                raise AssertionError(f"Standard launch did not select {label}")
        result.update(menu_tabs=sorted(FULL_TABS), selected_layout="Стандарт ПП")
    screenshot(device, folder, "developer")
    if demo:
        # Measure outside the central emoji and the capsule's corner radius.
        with Image.open(folder / "developer.png") as image:
            light = {}
            for name in sorted(SEGMENTS):
                left, top, right, bottom = bounds(button(nodes, name))
                width, height = right - left, bottom - top
                pixels = image.crop((left + width // 7, top + height // 3,
                                     left + width // 4, top + height * 2 // 3)).convert("L")
                light[name] = ImageStat.Stat(pixels).median[0]
        result["segment_luminance"] = light
        other = next(iter(SEGMENTS - {expected}))
        if light[expected] < light[other] + 10:
            raise AssertionError(f"Selected segment has no visible contrast: {light}")
    if not demo:
        tap(device, "Общее")
        ui(device, lambda tree: "Демо-режим" in labels(tree) and "Приложение" in labels(tree), "General developer controls")
    device.shell("input", "keyevent", "KEYCODE_BACK")
    device.shell("input", "keyevent", "KEYCODE_HOME")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--aapt2")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--reset", action="store_true", help="clear only the three preset packages on the explicitly selected Android emulator")
    for preset in PRESETS:
        parser.add_argument("--" + preset, required=True, type=Path)
    args = parser.parse_args()
    tool = package_tool(args.adb, args.aapt2)
    control = Device(args.adb, args.serial)
    user = control.shell("am", "get-current-user").strip()
    if not user.isdecimal():
        raise RuntimeError(f"Unexpected current Android user {user!r}")
    if args.reset and not (args.serial.startswith("emulator-") and control.shell("getprop", "ro.kernel.qemu") == "1"):
        raise RuntimeError("--reset requires an explicitly selected emulator-* serial and ro.kernel.qemu=1.")
    report = {"device": args.serial, "sdk": control.shell("getprop", "ro.build.version.sdk"), "user": user,
              "reset": args.reset, "presets": {}, "status": "running"}
    apks = {}
    version = None
    for preset, package in PRESETS.items():
        apk = getattr(args, preset.replace("-", "_"))
        info = subprocess.check_output([tool, "dump", "badging", apk], text=True)
        manifest = re.search(r"^package: name='([^']+)' versionCode='([^']+)' versionName='([^']+)'", info, re.M)
        if not manifest or manifest[1] != package:
            raise RuntimeError(f"{apk}: expected application ID {package} in its manifest")
        package_version = (manifest[2], manifest[3])
        if version and version != package_version:
            raise RuntimeError(f"{apk}: version {package_version} differs from the other presets {version}")
        version = package_version
        device = Device(args.adb, args.serial, package)
        before = state(device, user)
        if before and not args.reset and "notLaunched=true" not in before:
            raise RuntimeError(f"{package} already launched. Use a fresh emulator or --reset on a disposable emulator.")
        apks[preset] = apk
        report["presets"][preset] = {"package": package, "apk": apk.name, "sha256": digest(apk)}
    report["version_code"], report["version_name"] = version
    args.output.mkdir(parents=True, exist_ok=False)
    def save():
        temporary = args.output / "matrix.tmp"
        temporary.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
        temporary.replace(args.output / "matrix.json")
    save()
    try:
        # Install and verify all three together before the first launch.
        for preset, package in PRESETS.items():
            device = Device(args.adb, args.serial, package)
            if not state(device, user) or args.reset:
                # Replacing an APK changes its code for all Android users. Only replace on
                # the explicitly reset emulator; default installs never update another user.
                install = ["install", "--no-streaming", "--user", user]
                if args.reset:
                    install.append("-r")
                result = device.run(*install, apks[preset], timeout=240)
                if "Success" not in result:
                    raise RuntimeError(result)
            row = report["presets"][preset]
            if args.reset:
                if "Success" not in device.shell("pm", "clear", "--user", user, package):
                    raise RuntimeError(f"Could not establish fresh data for {package}")
                row["data_preparation"] = "pm clear --user " + user + " returned Success"
            else:
                row["data_preparation"] = "notLaunched=true"
            row["installed_sha256"] = installed_digest(device, user)
            if row["sha256"] != row["installed_sha256"]:
                raise RuntimeError(f"Installed bytes differ for {package}; use a matching fresh installation.")
            row["package_state_before_launch"] = state(device, user)
            if not args.reset and "notLaunched=true" not in row["package_state_before_launch"]:
                raise RuntimeError(f"Lost fresh state for {package}")
            save()
        for preset, package in PRESETS.items():
            row = report["presets"][preset]
            folder = args.output / preset
            folder.mkdir()
            device = Device(args.adb, args.serial, package)
            try:
                session(device, preset, folder, user, row)
            except (AssertionError, OSError, RuntimeError, subprocess.SubprocessError) as error:
                row.update(passed=False, error=str(error))
                try:
                    screenshot(device, folder, "failure")
                except (AssertionError, OSError, subprocess.SubprocessError) as capture_error:
                    row["screenshot_error"] = str(capture_error)
            else:
                row["passed"] = True
            save()
        report["status"] = "passed" if all(v.get("passed") for v in report["presets"].values()) else "failed"
    except Exception as error:
        report.update(status="failed", error=str(error))
        raise
    finally:
        save()
    print(f"{report['status']}: {args.output / 'matrix.json'}")
    return int(report["status"] != "passed")


if __name__ == "__main__":
    sys.exit(main())

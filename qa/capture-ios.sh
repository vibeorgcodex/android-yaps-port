#!/usr/bin/env bash
set -euo pipefail

usage() {
    cat <<'EOF'
Usage: qa/capture-ios.sh [new-output-directory]

Capture native iOS reference frames from a pinned upstream revision.
Requires macOS, Xcode 26.3, the iOS 26.0 simulator runtime, and Python 3.
Uses a disposable iPhone 17 Pro simulator and a temporary source checkout.
Default output: build/reports/ios-reference in this repository.
EOF
}

fail() {
    printf 'capture-ios: %s\n' "$*" >&2
    exit 1
}

if [[ "${1:-}" == --help || "${1:-}" == -h ]]; then
    usage
    exit 0
fi
if [[ $# -gt 1 ]]; then
    usage >&2
    exit 2
fi
[[ "$(uname -s)" == Darwin ]] || fail 'iOS capture requires macOS with Xcode 26.3 and CoreSimulator.'
for tool in xcodebuild xcrun git python3; do
    command -v "$tool" >/dev/null || fail "Required command missing: $tool"
done
if ! xcode_version="$(xcodebuild -version 2>&1)"; then
    fail "Select a complete Xcode 26.3 installation with DEVELOPER_DIR or xcode-select. $xcode_version"
fi
if ! [[ "${xcode_version%%$'\n'*}" =~ ^Xcode\ 26\.3(\.[0-9]+)?$ ]]; then
    fail 'Select Xcode 26.3 with DEVELOPER_DIR or xcode-select.'
fi

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
output_dir="${1:-$repo_root/build/reports/ios-reference}"
case "$output_dir" in
    /*) ;;
    *) output_dir="$(pwd -P)/$output_dir" ;;
esac
[[ ! -e "$output_dir" && ! -L "$output_dir" ]] || fail "Output path already exists: $output_dir"

source_url=https://github.com/dimazhuravlev/plus-proto-app.git
source_commit=44c5135b958609d22313bf7e31fbb0e9a225dc13
app_id=com.dima.PlusProtoApp
device_type=com.apple.CoreSimulator.SimDeviceType.iPhone-17-Pro
runtime=com.apple.CoreSimulator.SimRuntime.iOS-26-0
capture_delay=4
temp_dir="$(mktemp -d "${TMPDIR:-/tmp}/yaps-ios-capture.XXXXXX")"
simulator=''
cleanup() {
    if [[ -n "$simulator" ]]; then
        xcrun simctl shutdown "$simulator" >/dev/null 2>&1 || true
        if ! xcrun simctl delete "$simulator" >/dev/null 2>&1; then
            printf 'capture-ios: Could not remove disposable simulator %s\n' "$simulator" >&2
        fi
    fi
    rm -rf "$temp_dir"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

if ! xcrun simctl list -j > "$temp_dir/simulator-inventory.json"; then
    fail 'CoreSimulator is unavailable. Install and initialize the Xcode simulator components.'
fi
python3 - "$temp_dir/simulator-inventory.json" "$runtime" "$device_type" <<'PY'
import json
import sys

with open(sys.argv[1], encoding="utf-8") as stream:
    inventory = json.load(stream)
if not any(runtime.get("identifier") == sys.argv[2] and runtime.get("isAvailable")
           for runtime in inventory["runtimes"]):
    sys.exit("capture-ios: Install the iOS 26.0 simulator runtime in Xcode Settings.")
if not any(device.get("identifier") == sys.argv[3] for device in inventory["devicetypes"]):
    sys.exit("capture-ios: Xcode does not list the iPhone 17 Pro simulator device type.")
PY

source_dir="$temp_dir/source"
derived_dir="$temp_dir/derived"
pending_output="$temp_dir/frames"
mkdir "$pending_output"
git init -q "$source_dir"
git -C "$source_dir" fetch --no-tags --depth=1 "$source_url" "$source_commit"
git -C "$source_dir" -c core.hooksPath=/dev/null checkout -q --detach FETCH_HEAD
[[ "$(git -C "$source_dir" rev-parse HEAD)" == "$source_commit" ]] || fail 'Unexpected upstream revision.'
cp "$source_dir/APIKeys.example.swift" "$source_dir/PlusProtoApp/APIKeys.swift"

if ! (cd "$source_dir" && xcodebuild -project PlusProtoApp.xcodeproj -scheme PlusProtoApp \
    -configuration Debug -destination 'generic/platform=iOS Simulator' \
    -derivedDataPath "$derived_dir" -clonedSourcePackagesDirPath "$temp_dir/packages" \
    -onlyUsePackageVersionsFromResolvedFile \
    CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO DEVELOPMENT_TEAM= build
) > "$temp_dir/xcodebuild.log" 2>&1; then
    tail -60 "$temp_dir/xcodebuild.log" >&2
    fail 'Could not build the pinned iOS prototype.'
fi

app="$derived_dir/Build/Products/Debug-iphonesimulator/PlusProtoApp.app"
[[ -d "$app" ]] || fail 'Xcode did not produce PlusProtoApp.app for the simulator.'
if ! simulator="$(xcrun simctl create "Yaps reference ${temp_dir##*.}" "$device_type" "$runtime")"; then
    fail 'Could not create an iPhone 17 Pro for the iOS 26.0 runtime.'
fi
xcrun simctl boot "$simulator"
xcrun simctl bootstatus "$simulator" -b
xcrun simctl ui "$simulator" appearance dark
xcrun simctl status_bar "$simulator" override --time 9:41 --dataNetwork wifi \
    --wifiMode active --wifiBars 3 --cellularMode active --cellularBars 4 \
    --batteryState unplugged --batteryLevel 100

capture() {
    local state="$1" tab="$2"
    shift 2
    printf 'Capturing %s\n' "$state"
    xcrun simctl install "$simulator" "$app"
    xcrun simctl launch "$simulator" "$app_id" \
        -AppleLanguages '(ru)' -AppleLocale ru_RU \
        -debugMockFeed -debugFrozenFeed -debugNoSplash -debugTab "$tab" "$@"
    sleep "$capture_delay"
    xcrun simctl io "$simulator" screenshot "$pending_output/$state.png"
    xcrun simctl terminate "$simulator" "$app_id"
    # Reset only this simulator's app data so visits do not affect later captures.
    xcrun simctl uninstall "$simulator" "$app_id"
}

capture home plus
capture music music
capture cinema kinopoisk
capture books books
capture collection collection
capture search-keyboard plus -debugSearchFocus
capture search-offline plus -debugSearchQuery дюна -debugSearchOffline 1
capture action-music plus -debugActionBar music
capture action-movie plus -debugActionBar movie
capture action-book plus -debugActionBar book

python3 - "$pending_output" "$source_commit" "$xcode_version" "$capture_delay" <<'PY'
import json
from pathlib import Path
import struct
import sys

directory = Path(sys.argv[1])
files = sorted(directory.glob("*.png"))
for file in files:
    with file.open("rb") as stream:
        header = stream.read(24)
    if len(header) != 24 or header[:16] != b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR":
        sys.exit(f"capture-ios: Invalid PNG file {file.name}.")
    dimensions = struct.unpack(">II", header[16:])
    if dimensions != (1206, 2622):
        sys.exit(f"capture-ios: {file.name} has dimensions {dimensions}, expected 1206×2622.")
(directory / "manifest.json").write_text(json.dumps({
    "source_commit": sys.argv[2],
    "xcode": sys.argv[3].splitlines(),
    "device": "iPhone 17 Pro",
    "runtime": "iOS 26.0",
    "width_px": 1206,
    "height_px": 2622,
    "capture_delay_seconds": int(sys.argv[4]),
    "frames": [file.name for file in files],
}, indent=2) + "\n", encoding="utf-8")
PY

mkdir -p "$(dirname "$output_dir")"
mkdir "$output_dir"
cp "$pending_output/"*.png "$output_dir/"
cp "$pending_output/manifest.json" "$output_dir/"
printf 'iOS reference frames saved to %s\n' "$output_dir"

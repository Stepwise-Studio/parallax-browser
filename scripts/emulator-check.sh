#!/usr/bin/env bash
# Use only a dedicated test AVD. Tests change the browser's local data.
set -euo pipefail
cd "$(dirname "$0")/.."
device() { adb -s emulator-5560 "$@"; }
[[ "$(device emu avd name | head -1 | tr -d '\r')" == Parallax34 ]] || exit 1
device install -r app/build/outputs/apk/debug/app-debug.apk
device install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
result=$(device shell am instrument -w dev.parallax.browser.test/androidx.test.runner.AndroidJUnitRunner)
echo "$result"
grep -q 'OK (' <<<"$result"

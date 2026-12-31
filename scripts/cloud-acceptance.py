#!/usr/bin/env python3
"""Evidence runner for an authorized, disconnected, disposable Android emulator.

Default and --self-test never call ADB, aapt, Gradle, or modify a device. This script
does not start/stop an emulator, clear logs, erase app state, uninstall packages,
change settings, enable networking, download dependencies, or perform a build.
Run only after the test-runtime owner releases a dedicated synthetic emulator.

Example (both APKs must already have been built and signed):
  python3 scripts/cloud-acceptance.py --execute --serial emulator-5558 \
    --avd-name ParallaxBrowserQA --ack-disposable \
    --apk /path/app-debug.apk --test-apk /path/app-debug-androidTest.apk \
    --sha256 <app-sha256> --test-sha256 <test-sha256> \
    --commit <source-git-hash> --report-dir /path/new-acceptance-results

Require a pre-disconnected emulator (airplane=1, wifi=0, mobile_data=0 and no
default network). A designated operator must arrange it outside this script.
Existing installed Parallax packages are refused unless --allow-upgrade is
explicitly passed AND existing APK signers match the nominated artifacts.
A clean-image comparison is preferable. No automatic uninstall/pm clear.
Normal screenshots only; never capture or bypass security in private activity.
Aggregate gfxinfo is contextual evidence, not proof of hardware smoothness.
"""
from __future__ import annotations

import argparse
import csv
import hashlib
import json
from pathlib import Path
import re
import shlex
import statistics
import subprocess
import sys
import time
from datetime import datetime
import zipfile

APP = "dev.parallax.browser"
TEST = APP + ".test"
RUNNER = TEST + "/androidx.test.runner.AndroidJUnitRunner"
ACTIVITY = APP + "/.MainActivity"
LAUNCHER_NAMES = tuple(APP + ".Launcher" + name for name in (
    "Penumbra", "Rift", "Fold", "Beacon"))

CLASS = APP + ".AdversarialAcceptanceTest"
METHODS = (
    "finalLinksAndCompactRestore", "errorSubresourceRedirectSpaAndRecovery",
    "rapidExplicitNavigationSupersedesLateRestore", "actualImeRotationAndForm", "permissionDenyAndSameOriginStaleRequest",
    "privateProcessIsolationAndReset", "realRoomHistoryClearUndoRevisitRace",
    "clearSiteDataStopsLiveTabsAndPreservesLibrary", "actionBoundsAndRepeatableMotionWorkload",
)
LEGACY = tuple(APP + "." + name for name in (
    "BrowserTest", "IntegrationTest", "DeviceCheck", "RecoveryTest", "AppearanceTest",
    "BrowserToolsAcceptanceTest", "Revision02AcceptanceTest", "IdentitySettingsAcceptanceTest",
    "GlassAcceptanceTest", "HomeArtworkAcceptanceTest", "VisualLifecycleAcceptanceTest"
))
# Exact repaired APK priority: each whole formal class executes exactly once.
# Run the observed crash/menu/real-glass gates before the longer other suites.
REPAIR_PRIORITY = tuple(APP + "." + name for name in (
    "VisualLifecycleAcceptanceTest", "DeviceCheck", "Revision02AcceptanceTest",
    "GlassAcceptanceTest",
))
REPAIRED_PAIR = (
    "e56aae33059949e389867092c31ccc77aeb90a32",
    "9916cf009ff13952a464814c1a286a5bbf1153ef8b9e08771fd4c346be0394ae",
    "0eefa01c25a9d7118cde1ad13d6c7e79e0b55c0da7809b3a2d6ea29a270c5d49",
)
_OLDER_VERIFIED_PAIR = (
    "c7d44a9da6427db2818de9351e3b22d480027166",
    "c92b107a7ec8ba4a4340b2fe784ce326704599142956818242063c0a4c8eae06",
    "81aef1b4806d3788b51ab73a2e56c2d2be3fb0154a3dd2b4dd64885535290f36",
)
P0_EARLY = (
    "finalLinksAndCompactRestore", "errorSubresourceRedirectSpaAndRecovery",
    "privateProcessIsolationAndReset", "clearSiteDataStopsLiveTabsAndPreservesLibrary",
)
COMPARISON = (
    APP + ".IntegrationTest#wholeToolbarHidesAndRestoresOnScroll",
    APP + ".DeviceCheck#transparentBottomChromeAndLastLink",
)
SHA = re.compile("[0-9a-f]{64}")
SERIAL = re.compile(r"emulator-[0-9]{4,5}")
AVD_NAME = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,119}")
SAFE_SCREENSHOT = re.compile(r"[0-9a-f-]{36}-[a-z0-9-]+\.png")
SAFE_METRIC = re.compile(r"[0-9a-f-]{36}-[a-z0-9]+-(gfxinfo|memory|renderer)\.txt")
SAFE_GLASS_PIXELS = re.compile(r"[0-9a-f-]{36}-(?:chrome|menu)-pixels\.json")
SAFE_GLASS_FRAME = re.compile(r"[0-9a-f-]{36}-glass-framestats\.txt")
SOURCE = Path(__file__).resolve().parent.parent
FIXTURES = SOURCE / "app/src/androidTest/assets/qa"


def parser():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--execute", action="store_true", help="Explicitly opt in to the actual run.")
    p.add_argument("--self-test", action="store_true", help="Pure local parser/fixture self-test; no device/tool calls.")
    p.add_argument("--serial", help="Exact emulator-NNNN serial; never implicit.")
    p.add_argument("--avd-name", help="Exact name from this reserved emulator's console.")
    p.add_argument("--ack-disposable", action="store_true", help="Confirm designated emulator contains only synthetic test data.")
    p.add_argument("--apk", type=Path)
    p.add_argument("--test-apk", type=Path)
    p.add_argument("--sha256", help="Expected SHA-256 of the exact candidate APK.")
    p.add_argument("--test-sha256", help="Expected SHA-256 of the exact instrumentation APK.")
    p.add_argument("--commit", help="Full source git commit SHA for the candidate.")
    p.add_argument("--report-dir", type=Path, help="New report directory. Existing directory is refused.")
    p.add_argument("--adb", default="adb")
    p.add_argument("--aapt", default="aapt")
    p.add_argument("--apksigner", default="apksigner")
    p.add_argument("--verified-signer-cache", type=Path,
        help="Use only previously verified exact e56aae3/c7d44a9/9137032 APK hashes and original hash-pinned apksigner output in this directory. Explicitly gated; no general signature bypass. Avoid redundant external JVM during guarded QA.")
    p.add_argument("--zipalign", default="zipalign")
    p.add_argument("--allow-upgrade", action="store_true",
        help="Permit replacing an existing app/test APK ONLY if its signing cert matches. Never uninstalls.")
    p.add_argument("--full-legacy", action="store_true",
        help="Run the complete intentionally refit existing regression classes; report exact outcomes and conditional sensor/system prerequisites.")
    p.add_argument("--repair-priority", action="store_true",
        help="For the exact repaired e56aae3 pair and complete full suite only: run visual lifecycle, DeviceCheck, Revision02 and Glass first, each formal class once.")
    p.add_argument("--stage", choices=("startup","p0","complete"), default="complete",
        help="Startup-only or early P0 subset stops before full acceptance; complete is the default. Every stage includes exact install/hash and 10 cold+10 warm launches.")
    p.add_argument("--baseline-reference", action="store_true",
        help="On an independently supplied old app/test pair, run the same install/startup and two older scroll methods. Comparison only, never acceptance.")
    p.add_argument("--comparison-legacy", action="store_true",
        help="Additionally run the same two legacy scroll methods as separately labelled comparisons on a candidate.")
    p.add_argument("--motion-repetitions", type=int, choices=range(0,6), default=0,
        help="Separately labelled repetitions of the same synthetic motion workload (0–5), never counted as additional formal passes. Use on exact preview reference and final candidate for measured comparison.")
    p.add_argument("--only", action="append", choices=METHODS,
        help="Run a targeted new test method (can repeat). A partial run is marked as incomplete.")
    return p


def need(condition, message):
    if not condition:
        raise RuntimeError(message)


def sha256(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def pure_arguments(a):
    need(bool(a.serial and SERIAL.fullmatch(a.serial)), "Explicit local emulator-NNNN serial required; physical or remote serial refused")
    need(bool(a.avd_name and AVD_NAME.fullmatch(a.avd_name)), "Exact reserved AVD name required")
    need(a.ack_disposable, "--ack-disposable must explicitly authorize the dedicated synthetic device")
    need(a.apk is not None and a.test_apk is not None and a.report_dir is not None, "Both APKs and a new report directory are required")
    need(bool(a.sha256 and SHA.fullmatch(a.sha256)), "Exact candidate SHA-256 is required (lowercase hex)")
    need(bool(a.test_sha256 and SHA.fullmatch(a.test_sha256)), "Exact test APK SHA-256 is required")
    need(bool(a.commit and re.fullmatch("[0-9a-f]{40}", a.commit)), "Full source commit hash is required")
    pair = (a.commit, a.sha256, a.test_sha256)
    if a.verified_signer_cache is not None:
        need(pair in (_OLDER_VERIFIED_PAIR, REPAIRED_PAIR)
             and a.verified_signer_cache.is_dir() and not a.baseline_reference,
             "Recorded signer evidence is only authorized for the two exact actually verified build pairs")
    if a.repair_priority:
        need(pair == REPAIRED_PAIR and a.stage=="complete" and a.full_legacy and
             not a.baseline_reference and not a.only,
             "Repair priority is only for the exact repaired pair in the complete full regression")
    need(not (a.only and a.full_legacy), "Use a full suite or a targeted run, not both")
    need(not (a.baseline_reference and (a.only or a.full_legacy or a.comparison_legacy or a.stage!="complete")),
         "Baseline comparison mode does not run candidate acceptance")
    need(not (a.motion_repetitions and (a.stage!="complete" or a.only)), "Motion comparisons require complete or baseline-reference stage")
    need(not (a.stage!="complete" and (a.only or a.full_legacy or a.comparison_legacy)),
         "Startup/P0 stages are intentionally partial; do not combine with complete-suite flags")


def offline_state(airplane, wifi, mobile, connectivity):
    return (airplane.strip() == "1" and wifi.strip() == "0" and mobile.strip() == "0" and
            re.search(r"(?im)^\s*Active default network:\s*(?:none|null)\s*$", connectivity) is not None)


def certificate_digests(text):
    return sorted(set(x.lower() for x in re.findall(
        r"(?im)^Signer #\d+ certificate SHA-256 digest:\s*([a-f0-9]{64})\s*$", text)))


# Original actual apksigner --verbose --print-certs output, NOT simulated.
# These six exact files were verified in actual prior QA and exact offline
# builds, including the reviewed repaired source e56aae3. The same cert, flags and tool yield identical log
# bytes. Package-specific exact digests are pinned independently; unknown
# APK bytes or unverified logs are always refused in recorded mode.
_VERIFIED_SIGNER_LOG_SHA = "0ea500b0240c45e179aaa4f9aa554df934763f89dd3cf2f432f9df200bc99301"
_VERIFIED_SIGNER_CERT = "f417162895c49ee5377625ee392d65b78bdc4699c7d913328d2fa2c082c875ee"
_VERIFIED_SIGNER_ENTRIES = {
    (APP, REPAIRED_PAIR[1]): "repaired-app.txt",
    (TEST, REPAIRED_PAIR[2]): "repaired-test.txt",
    (APP, "c92b107a7ec8ba4a4340b2fe784ce326704599142956818242063c0a4c8eae06"): "candidate-app.txt",
    (TEST, "81aef1b4806d3788b51ab73a2e56c2d2be3fb0154a3dd2b4dd64885535290f36"): "candidate-test.txt",
    (APP, "81366facae7b401f31192cab35f5ec27a880773fc7a552453e80ce704e7194a0"): "prior-app.txt",
    (TEST, "b9a0261a0666677da27e6137b5d7a66b2b95ca2e4cee6b95c13a331b5e6797d3"): "prior-test.txt",
}


def recorded_signer_entry(pkg, apk_sha):
    name = _VERIFIED_SIGNER_ENTRIES.get((pkg, apk_sha))
    need(name is not None, "No previously verified exact APK bytes for recorded signer evidence")
    return name


def read_verified_signer(path, pkg, cache_dir):
    digest = sha256(path)
    evidence = cache_dir / recorded_signer_entry(pkg, digest)
    need(evidence.is_file() and not evidence.is_symlink() and
         sha256(evidence) == _VERIFIED_SIGNER_LOG_SHA,
         "Missing or changed real archived apksigner output")
    sign = evidence.read_text()
    need(sign.startswith("Verifies\n") and
         "Verified using v2 scheme (APK Signature Scheme v2): true" in sign and
         certificate_digests(sign) == [_VERIFIED_SIGNER_CERT],
         "Archived signature output is not a verified exact v2 signer record")
    return sign, digest


def parse_instrumentation(text, code, full_class=False):
    # AndroidJUnitRunner often exits shell success even when tests failed. Tests are
    # counted from individual status transitions, not the overall process result.
    statuses = [int(x) for x in re.findall(r"(?m)^INSTRUMENTATION_STATUS_CODE:\s*(-?\d+)\s*$", text)]
    passed, failed = statuses.count(0), statuses.count(-1) + statuses.count(-2)
    skipped = statuses.count(-3) + statuses.count(-4)
    terminal = re.findall(r"(?m)^INSTRUMENTATION_CODE:\s*(-?\d+)\s*$", text)
    if code != 0 or failed or not terminal or terminal[-1] != "-1" or "FAILURES!!!" in text:
        result = "FAIL"
    elif skipped or not passed:
        result = "BLOCKED"
    elif not full_class and passed != 1:
        result = "FAIL"
    else:
        result = "PASS"
    return dict(result=result, passed=passed, failed=failed, skipped=skipped,
                terminal=terminal[-1] if terminal else None, adb_exit=code)


def canonical_component(component):
    package, separator, name = component.partition("/")
    if not separator or package != APP:
        return None
    if name.startswith("."):
        name = APP + name
    return APP + "/" + name


def binary_manifest_elements(text):
    """Parse only aapt dump xmltree structure; no guessed launcher from badging."""
    roots, stack = [], []
    for line in text.splitlines():
        element = re.match(r"^(\s*)E: ([\w:-]+)(?:\s|$)", line)
        if element:
            indent = len(element[1]); node = dict(tag=element[2], attrs={}, children=[])
            while stack and stack[-1][0] >= indent:
                stack.pop()
            if stack: stack[-1][1]["children"].append(node)
            else: roots.append(node)
            stack.append((indent, node))
            continue
        attribute = re.match(r"^\s*A: ([\w:-]+)(?:\([^)]*\))?=(.*)$", line)
        if attribute and stack:
            key, raw = attribute[1], attribute[2]
            quoted = re.match(r'^"([^"]*)"', raw)
            typed = re.fullmatch(r"\(type 0x12\)(0x[0-9a-fA-F]+)", raw)
            value = quoted[1] if quoted else (int(typed[1],16) != 0 if typed else raw)
            stack[-1][1]["attrs"][key] = value
    return roots


def launcher_manifest_mode(manifest, badging, baseline=False):
    # aapt/aapt2 omit launchable-activity for adaptive aliases in the
    # actual SDK36 badging output. Verify the exact signed binary manifest
    # subtree instead, and still require an actual one-component resolved
    # launcher after installation. Do not invent or rewrite tool output.
    launchable = re.findall(r"(?m)^launchable-activity: name='([^']+)'", badging)
    if baseline:
        need(APP + ".MainActivity" in launchable, "Reference launcher is not original MainActivity")
        return "legacy"
    if launchable:
        need(APP + ".LauncherPenumbra" in launchable and all(name in LAUNCHER_NAMES for name in launchable),
             "Badging unexpectedly names an unrecognized launcher")
    roots = binary_manifest_elements(manifest)
    actual = [node for node in roots if node["tag"] == "manifest"]
    need(len(actual) == 1, "Expected exactly one actual binary manifest")
    apps = [node for node in actual[0]["children"] if node["tag"] == "application"]
    need(len(apps) == 1, "Expected exactly one application")
    def name(node, key="android:name"):
        raw = node["attrs"].get(key, "")
        return APP + raw if isinstance(raw, str) and raw.startswith(".") else raw
    def filters(node):
        return [n for n in node["children"] if n["tag"] == "intent-filter"]
    def values(node, tag, key="android:name"):
        return {c["attrs"].get(key) for c in node["children"] if c["tag"] == tag}
    def is_launcher(f):
        return ("android.intent.action.MAIN" in values(f, "action") and
                "android.intent.category.LAUNCHER" in values(f, "category"))
    components = [n for n in apps[0]["children"] if n["tag"] in ("activity", "activity-alias")]
    mains = [n for n in components if n["tag"] == "activity" and name(n) == APP + ".MainActivity"]
    need(len(mains) == 1 and mains[0]["attrs"].get("android:exported") is True and
         mains[0]["attrs"].get("android:enabled", True) is True,
         "Exact real MainActivity missing/disabled/not exported")
    need(any(values(f, "action") == {"android.intent.action.VIEW"} and
             {"android.intent.category.DEFAULT","android.intent.category.BROWSABLE"} <= values(f,"category") and
             {"http","https"} == values(f,"data","android:scheme") for f in filters(mains[0])),
         "MainActivity must retain the real HTTP(S) VIEW/BROWSABLE route")
    aliases = {}
    for node in components:
        if node["tag"] == "activity":
            need(not any(is_launcher(f) for f in filters(node)), "Unexpected direct launcher activity")
            continue
        key = name(node); attrs = node["attrs"]
        need(key in LAUNCHER_NAMES and key not in aliases and
             name(node, "android:targetActivity") == APP + ".MainActivity" and
             isinstance(attrs.get("android:enabled"), bool) and attrs.get("android:exported") is True,
             "Unexpected/duplicate/disabled-state alias target")
        fs = filters(node)
        need(len(fs) == 1 and values(fs[0], "action") == {"android.intent.action.MAIN"} and
             values(fs[0], "category") == {"android.intent.category.LAUNCHER"} and
             not values(fs[0], "data", "android:scheme"),
             "Each exact alias must declare only one MAIN/LAUNCHER filter")
        aliases[key] = attrs["android:enabled"]
    need(set(aliases) == set(LAUNCHER_NAMES) and [n for n,v in aliases.items() if v] == [APP + ".LauncherPenumbra"],
         "Expected exactly one manifest-default Penumbra alias among four variants")
    return "aliases"

def parse_launcher_query(text, mode):
    names = []
    for line in text.splitlines():
        component = canonical_component(line.strip())
        if component is not None:
            names.append(component)
    expected = [canonical_component(ACTIVITY)] if mode == "legacy" else [APP + "/" + n for n in LAUNCHER_NAMES]
    need(len(names) == 1 and names[0] in expected, "Expected exactly one actual enabled recognized launcher component")
    return names[0]


def parse_normal_foreground(text, mode):
    # Prefer Android's top resumed activity, not a background recents record.
    # Every reported resumed target must be an already verified normal target.
    lines = text.splitlines()
    top = [line for line in lines if "topResumedActivity" in line]
    resumed = top or [line for line in lines if "mResumedActivity" in line]
    allowed = {canonical_component(ACTIVITY)}
    if mode == "aliases":
        allowed.update(APP + "/" + n for n in LAUNCHER_NAMES)
    if not resumed:
        return False
    for line in resumed:
        # ActivityRecord{... u0 package/.Class t...} canonicalizes only an exact
        # package component; an unknown/other app or private activity fails.
        match = re.search(r"\bu\d+\s+([\w.]+/[\w.]+)(?:\s|\})", line)
        if match is None or canonical_component(match[1]) not in allowed:
            return False
    return True


def parse_start(text, code, mode="cold", launched=ACTIVITY):
    status = re.search(r"(?m)^Status:\s*(\w+)\s*$", text)
    total = re.search(r"(?m)^TotalTime:\s*(\d+)\s*$", text)
    wait = re.search(r"(?m)^WaitTime:\s*(\d+)\s*$", text)
    activity = re.search(r"(?m)^Activity:\s*(\S+)\s*$", text)
    task_return = ("its current task has been brought to the front" in text and
                   mode == "warm" and wait is not None)
    valid_activity = activity is not None and canonical_component(activity[1]) in (
        canonical_component(ACTIVITY), canonical_component(launched))
    ok = code == 0 and status is not None and status[1] == "ok" and valid_activity and (total is not None or task_return)
    return dict(result="PASS" if ok else "FAIL",
                total_ms=int(total[1]) if total else None,
                wait_ms=int(wait[1]) if wait else None,
                timing_source="TotalTime" if total else ("WaitTime (task-front only)" if task_return else "unavailable"))


def framestats(text):
    """Parse each complete PROFILEDATA CSV, keeping unique IntendedVsync rows only.
    Do not turn dropped/missing/invalid frame rows into zero-duration 'good' frames.
    This is app-window frame data, not all renderer/compositor frames."""
    durations = []
    seen = set()
    invalid = 0
    in_profile = False
    header = None
    for line in text.splitlines():
        if line.strip() == "---PROFILEDATA---":
            in_profile = not in_profile
            header = None
            continue
        if not in_profile or "," not in line:
            continue
        values = next(csv.reader([line.strip().rstrip(",")]))
        if values[0] == "Flags":
            header = values
            continue
        if header is None:
            continue
        if len(values) != len(header):
            invalid += 1
            continue
        row = dict(zip(header, values))
        try:
            if int(row["Flags"]) != 0:
                invalid += 1
                continue
            start, finish = int(row["IntendedVsync"]), int(row["FrameCompleted"])
            # Android may publish sentinel timestamps for incomplete frames.
            key = (row.get("FrameTimelineVsyncId", ""), start)
            if start < 0 or finish <= start or finish >= 9_000_000_000_000_000_000 or key in seen:
                invalid += 1
                continue
            seen.add(key)
            durations.append((finish - start) / 1_000_000)
        except (KeyError, ValueError):
            invalid += 1
    durations.sort()
    return dict(valid_frames=len(durations), excluded_frames=invalid,
                p50_ms=round(statistics.median(durations), 2) if durations else None,
                p95_ms=round(durations[max(0, (95*len(durations)+99)//100 - 1)], 2) if durations else None,
                over_16_67_ms=sum(x > 16.67 for x in durations),
                over_50_ms=sum(x > 50 for x in durations))


def self_test():
    manifest = (
        'E: manifest (line=1)\n'
        '  E: application (line=15)\n'
        '    E: activity (line=20)\n'
        f'      A: android:name(0x01010003)="{APP}.MainActivity"\n'
        '      A: android:exported(0x01010010)=(type 0x12)0xffffffff\n'
        '      E: intent-filter (line=21)\n'
        '        E: action (line=22)\n'
        '          A: android:name(0x01010003)="android.intent.action.VIEW"\n'
        '        E: category (line=23)\n'
        '          A: android:name(0x01010003)="android.intent.category.DEFAULT"\n'
        '        E: category (line=24)\n'
        '          A: android:name(0x01010003)="android.intent.category.BROWSABLE"\n'
        '        E: data (line=25)\n'
        '          A: android:scheme(0x01010027)="https"\n'
        '        E: data (line=26)\n'
        '          A: android:scheme(0x01010027)="http"\n' +
        "\n".join(
            '    E: activity-alias (line=25)\n'
            f'      A: android:name(0x01010003)="{name}"\n'
            '      A: android:targetActivity(0x01010202)=".MainActivity"\n'
            '      A: android:exported(0x01010010)=(type 0x12)0xffffffff\n'
            f'      A: android:enabled(0x0101000e)=(type 0x12){"0xffffffff" if name.endswith("Penumbra") else "0x0"}\n'
            '      E: intent-filter (line=27)\n'
            '        E: action (line=28)\n'
            '          A: android:name(0x01010003)="android.intent.action.MAIN"\n'
            '        E: category (line=29)\n'
            '          A: android:name(0x01010003)="android.intent.category.LAUNCHER"'
            for name in LAUNCHER_NAMES))
    assert launcher_manifest_mode(manifest, f"launchable-activity: name='{APP}.LauncherPenumbra'") == "aliases"
    assert launcher_manifest_mode(manifest, "") == "aliases"
    bad_variants = [
        manifest.replace('android.intent.category.LAUNCHER','android.intent.category.DEFAULT',1),
        manifest.replace('android:targetActivity(0x01010202)=".MainActivity"',
                         'android:targetActivity(0x01010202)=".PrivateActivity"',1),
        manifest.replace('android:enabled(0x0101000e)=(type 0x12)0x0',
                         'android:enabled(0x0101000e)=(type 0x12)0xffffffff',1),
        manifest.replace('android.intent.category.BROWSABLE','android.intent.category.HOME',1),
        manifest.replace(f'{APP}.LauncherRift',f'{APP}.LauncherFake'),
    ]
    for invalid in bad_variants:
        try:
            launcher_manifest_mode(invalid, "")
            raise AssertionError("Unsafe binary launcher manifest should be refused")
        except RuntimeError:
            pass
    assert launcher_manifest_mode("", f"launchable-activity: name='{APP}.MainActivity'", True) == "legacy"
    assert parse_launcher_query(f"1 activities found:\n{APP}/.LauncherPenumbra\n", "aliases") == APP+"/"+APP+".LauncherPenumbra"
    assert parse_normal_foreground(f"topResumedActivity=ActivityRecord{{123 u0 {APP}/.LauncherPenumbra t12}}", "aliases")
    assert parse_normal_foreground(f"mResumedActivity: ActivityRecord{{123 u0 {APP}/.MainActivity t12}}", "legacy")
    assert not parse_normal_foreground(f"topResumedActivity=ActivityRecord{{456 u0 {APP}/.PrivateActivity t22}}\nmResumedActivity: ActivityRecord{{123 u0 {APP}/.MainActivity t12}}", "aliases")
    assert not parse_normal_foreground("topResumedActivity=ActivityRecord{123 u0 com.other/.Main t33}", "aliases")
    assert not parse_normal_foreground(f"topResumedActivity=ActivityRecord{{123 u0 {APP}/.LauncherPenumbra t12}}", "legacy")
    try:
        parse_launcher_query(f"{APP}/.LauncherPenumbra\n{APP}/.LauncherRift\n", "aliases")
        raise AssertionError("Duplicate launcher should be refused")
    except RuntimeError:
        pass
    for serial, allowed in (("emulator-5554", True), ("emulator-12345", True),
                             ("R58M123", False), ("192.168.1.3:5555", False), ("emulator-abc", False)):
        assert bool(SERIAL.fullmatch(serial)) == allowed
    assert len(REPAIR_PRIORITY) == len(set(REPAIR_PRIORITY)) and set(REPAIR_PRIORITY) <= set(LEGACY)
    assert recorded_signer_entry(APP, REPAIRED_PAIR[1]) == "repaired-app.txt"
    assert recorded_signer_entry(TEST, REPAIRED_PAIR[2]) == "repaired-test.txt"
    assert recorded_signer_entry(APP, "c92b107a7ec8ba4a4340b2fe784ce326704599142956818242063c0a4c8eae06") == "candidate-app.txt"
    assert recorded_signer_entry(TEST, "b9a0261a0666677da27e6137b5d7a66b2b95ca2e4cee6b95c13a331b5e6797d3") == "prior-test.txt"
    for pkg, digest in [(APP, "0"*64), (TEST, "c92b107a7ec8ba4a4340b2fe784ce326704599142956818242063c0a4c8eae06")]:
        try:
            recorded_signer_entry(pkg, digest)
            raise AssertionError("Unknown or wrong-package exact signer cache should be refused")
        except RuntimeError:
            pass
    assert offline_state("1", "0", "0", "Active default network: none\n")
    for state in (("0", "0", "0", "Active default network: none"),
                  ("1", "1", "0", "Active default network: none"),
                  ("1", "0", "0", "Active default network: 100"),
                  ("1", "0", "0", "unfamiliar output")):
        assert not offline_state(*state)
    assert parse_instrumentation("INSTRUMENTATION_STATUS_CODE: 0\nINSTRUMENTATION_CODE: -1", 0)["result"] == "PASS"
    assert parse_instrumentation("INSTRUMENTATION_STATUS_CODE: -2\nINSTRUMENTATION_CODE: -1", 0)["result"] == "FAIL"
    assert parse_instrumentation("INSTRUMENTATION_STATUS_CODE: -4\nINSTRUMENTATION_CODE: -1", 0)["result"] == "BLOCKED"
    assert parse_instrumentation("INSTRUMENTATION_CODE: -1", 0)["result"] == "BLOCKED"
    assert parse_instrumentation("INSTRUMENTATION_STATUS_CODE: 0", 0)["result"] == "FAIL"
    assert parse_start("Status: ok\nActivity: "+ACTIVITY+"\nTotalTime: 42\nWaitTime: 45", 0)["total_ms"] == 42
    reused = "Warning: Activity not started, its current task has been brought to the front\nStatus: ok\nLaunchState: UNKNOWN (0)\nActivity: "+ACTIVITY+"\nWaitTime: 61\nComplete"
    assert parse_start(reused,0,"warm") == {"result":"PASS", "total_ms":None, "wait_ms":61, "timing_source":"WaitTime (task-front only)"}
    assert parse_start(reused,0,"cold")["result"] == "FAIL"
    assert parse_start(reused.replace(ACTIVITY,"other/.Main"),0,"warm")["result"] == "FAIL"
    assert parse_start("Status: timeout", 0)["result"] == "FAIL"
    frames = """---PROFILEDATA---
Flags,IntendedVsync,FrameCompleted,
0,100000000,110000000,
0,120000000,180000000,
1,200000000,210000000,
---PROFILEDATA---"""
    assert framestats(frames) == {"valid_frames": 2, "excluded_frames": 1, "p50_ms": 35.0,
        "p95_ms": 60.0, "over_16_67_ms": 1, "over_50_ms": 1}
    assert certificate_digests("Signer #1 certificate SHA-256 digest: " + "f"*64) == ["f"*64]
    for filename in ("fixture.html", "error.html", "README.md"):
        path = FIXTURES / filename
        assert path.is_file() and path.stat().st_size > 64, path
    fixture_text = (FIXTURES / "fixture.html").read_text()
    assert "e.isTrusted" in fixture_text and "pointerdown" in fixture_text
    assert all(s in fixture_text for s in ("history.pushState", "location.replace", "missing-image",
                                            "navigator.geolocation", "localStorage", "document.cookie"))
    assert not re.search(r'(?:src|href)\s*=\s*["\']https?://', fixture_text)
    print("PASS: pure guard/parser/fixture assertions. No device or Android runtime accessed.")


class Run:
    def __init__(self, a):
        self.a = a
        self.out = a.report_dir
        self.results = []
        self.runtime = {}
        self.log_start = None

    def command(self, args, timeout=60, check=True):
        # Offline assertion is separately verified. Never inherit an implicit ADB serial.
        try:
            result = subprocess.run([str(x) for x in args], capture_output=True, text=True,
                                    errors="replace", timeout=timeout)
        except subprocess.TimeoutExpired as e:
            raise RuntimeError(f"Timed out: {shlex.join(map(str,args))}") from e
        if check and result.returncode != 0:
            raise RuntimeError(f"Failed ({result.returncode}): {shlex.join(map(str,args))}\n{result.stderr.strip()}\n{result.stdout.strip()}")
        return result

    def adb(self, *args, **kw):
        return self.command([self.a.adb, "-s", self.a.serial, *args], **kw)

    def shell(self, *args, **kw):
        return self.adb("shell", *args, **kw)

    def write(self, filename, text):
        (self.out / filename).write_text(text, encoding="utf-8")

    def record(self, name, result, **details):
        row = {"name": name, "result": result, **details}
        self.results.append(row)
        self.save_results()
        print(json.dumps(row, ensure_ascii=False), flush=True)

    def save_results(self):
        data = {"mode": "comparison-only-baseline" if self.a.baseline_reference else "candidate",
                "stage":self.a.stage,
                "repair_priority":getattr(self.a,"repair_priority",False),
                "candidate_commit": self.a.commit, "candidate_sha256": self.a.sha256,
                "test_sha256": self.a.test_sha256, "runtime": self.runtime,
                "results": self.results,
                "limitations": [
                    "No real network, HTTP 3xx transport, real TLS failure, sensor grant, hardware biometric, or private DOM read is inferred.",
                    "Native screenshots require independent visual review; secure private window flags are not a screenshot-denial pixel test.",
                    "Emulator frame data does not establish physical-device, battery, or 120Hz performance.",
                    "No device settings, existing emulator, package data or signer are silently overwritten, erased or uninstalled."
                ]}
        self.write("results.json", json.dumps(data, indent=2, ensure_ascii=False) + "\n")

    def preflight(self):
        # Reject a maliciously mislabeled serial before issuing any device-changing command.
        devices = self.command([self.a.adb, "devices", "-l"]).stdout
        matching = [line.split() for line in devices.splitlines() if line.split()[:1] == [self.a.serial]]
        need(len(matching) == 1 and matching[0][1:2] == ["device"], "Serial must be uniquely connected and authorized")
        need(self.adb("get-state").stdout.strip() == "device", "ADB device unavailable")
        qemu = [self.shell("getprop", prop).stdout.strip() for prop in ("ro.kernel.qemu", "ro.boot.qemu")]
        need("1" in qemu, "Physical / unknown device refused: QEMU properties absent")
        avd = self.adb("emu", "avd", "name").stdout.splitlines()
        need(self.a.avd_name in [x.strip() for x in avd if x.strip() != "OK"], "Exact console AVD name mismatch")
        need(self.shell("getprop", "sys.boot_completed").stdout.strip() == "1", "AVD is not booted")
        self.verify_offline()
        # Capture runtime metadata (never device account identifiers).
        for key, args in {
            "api": ("getprop","ro.build.version.sdk"), "abi": ("getprop","ro.product.cpu.abi"),
            "display_size": ("wm","size"), "density": ("wm","density"),
            "font_scale": ("settings","get","system","font_scale"),
            "theme": ("cmd","uimode","night"), "animation_scale": ("settings","get","global","animator_duration_scale"),
            "navigation_mode": ("settings","get","secure","navigation_mode"),
            "webview": ("dumpsys","webviewupdate"),
            "display": ("dumpsys","display"),
        }.items():
            result = self.shell(*args, check=False)
            self.runtime[key] = result.stdout.strip()
        self.runtime["avd_name"] = self.a.avd_name
        self.runtime["serial"] = self.a.serial
        self.runtime["captured_utc"] = datetime.now().astimezone().isoformat()
        self.log_start = self.shell("date", r"+%m-%d\ %H:%M:%S").stdout.strip() + ".000"
        need(re.fullmatch(r"\d\d-\d\d \d\d:\d\d:\d\d\.000", self.log_start) is not None,
             "Unrecognized device log timestamp; refuse ambiguous log collection")
        self.record("emulator-safety-and-offline", "PASS", qemu=qemu)

    def verify_offline(self):
        fields = [self.shell("settings","get","global", name).stdout for name in
                  ("airplane_mode_on","wifi_on","mobile_data")]
        connection = self.shell("dumpsys","connectivity").stdout
        need(offline_state(*fields, connection),
             "Emulator must already be disconnected: airplane=1, wifi=0, mobile_data=0, Active default network: none. No device/network settings changed.")

    def verified_signature(self, path, pkg, prior=False):
        if self.a.verified_signer_cache is None:
            flags = ["verify", "--print-certs"] if prior else ["verify", "--verbose", "--print-certs"]
            return self.command([self.a.apksigner, *flags, path]).stdout
        sign, exact_sha = read_verified_signer(path, pkg, self.a.verified_signer_cache)
        self.record(("prior-" if prior else "") + "recorded-signature-"+pkg, "PASS",
                    apk_sha256=exact_sha, verifier_output_sha256=_VERIFIED_SIGNER_LOG_SHA,
                    verification="Original real apksigner output from prior verified build/QA; exact APK bytes rechecked; no new JVM invoked")
        return sign

    def artifact(self, path, expected, pkg, test=False):
        need(path.is_file() and path.suffix == ".apk", f"Missing APK: {path}")
        need(sha256(path) == expected, f"SHA-256 mismatch: {path.name}")
        with zipfile.ZipFile(path) as zf:
            need(zf.testzip() is None, f"APK ZIP CRC failure: {path.name}")
        badging = self.command([self.a.aapt, "dump", "badging", path]).stdout
        name = re.search(r"(?m)^package: name='([^']+)'", badging)
        need(name and name[1] == pkg, f"Unexpected package in {path.name}")
        if test:
            manifest = self.command([self.a.aapt, "dump", "xmltree", path, "AndroidManifest.xml"]).stdout
            need(re.search(r'android:targetPackage[^\n]*"' + re.escape(APP) + r'"', manifest),
                 "Test APK does not instrument exact nominated app")
            need("androidx.test.runner.AndroidJUnitRunner" in manifest, "Unexpected instrumentation runner")
        else:
            manifest = self.command([self.a.aapt, "dump", "xmltree", path, "AndroidManifest.xml"]).stdout
            self.launcher_mode = launcher_manifest_mode(manifest, badging, self.a.baseline_reference)
            need(not re.search(r"(?im)^.*android:testOnly[^\n]*(?:0xffffffff|\btrue\b)", manifest),
                 "Candidate manifest is testOnly; release check refuses it")
            alignment = self.command([self.a.zipalign,"-c","-P","16","-v","4",path])
            self.write(pkg+"-zipalign.txt",alignment.stdout+alignment.stderr)
        sign = self.verified_signature(path, pkg)
        certs = certificate_digests(sign)
        need(certs, "No verified signing certificate digest")
        self.write(pkg+"-badging.txt", badging)
        self.write(pkg+"-signature.txt", sign)
        self.record("artifact-"+pkg, "PASS", sha256=expected, size_bytes=path.stat().st_size, certs=certs)
        return certs

    def install(self, path, pkg, certs):
        paths = self.shell("pm","path",pkg,check=False).stdout.splitlines()
        paths = [x.strip().removeprefix("package:") for x in paths if x.startswith("package:")]
        if paths:
            need(self.a.allow_upgrade, f"Existing package {pkg} refused. Use new disposable AVD or explicit --allow-upgrade.")
            need(len(paths) == 1 and paths[0].endswith(".apk"), "Existing split or unknown package refused")
            existing = self.out / (pkg+"-previous.apk")
            # Copy only the known test application package; never read arbitrary APK/data.
            self.adb("pull", paths[0], existing)
            try:
                prior = self.verified_signature(existing, pkg, prior=True)
                need(certificate_digests(prior) == certs, f"Signer mismatch for {pkg}, no install attempted")
            finally:
                existing.unlink(missing_ok=True)
        self.verify_offline()
        args = ["install"] + (["-r"] if paths else []) + (["-t"] if pkg == TEST else []) + [path]
        result = self.adb(*args, timeout=180, check=False)
        self.write(pkg+"-install.txt", result.stdout+result.stderr)
        ok = result.returncode == 0 and re.search(r"(?m)^Success\s*$", result.stdout)
        self.record("install-"+pkg, "PASS" if ok else "FAIL", mode="upgrade" if paths else "fresh")
        need(ok, f"Installation failed for {pkg}; see explicit log (no erase or fallback uninstall)")
        installed = self.shell("pm","path",pkg).stdout
        clean_paths = [x.removeprefix("package:").strip() for x in installed.splitlines() if x.startswith("package:")]
        need(len(clean_paths) == 1, "Installed package unexpectedly split")
        actual_hash = self.shell("sha256sum",clean_paths[0],check=False).stdout.strip().split()
        # Android shell normally cannot read other apps' package files on certain builds.
        # If permission blocks direct hash, pull exactly this test package and hash locally.
        if not actual_hash or not SHA.fullmatch(actual_hash[0]):
            copy = self.out / (pkg+"-verify-installed.apk")
            self.adb("pull",clean_paths[0],copy)
            try:
                actual_hash = [sha256(copy)]
            finally:
                copy.unlink(missing_ok=True)
        need(actual_hash[0] == sha256(path), f"Installed APK bytes differ from exact nominated artifact: {pkg}")
        self.record("installed-hash-"+pkg,"PASS",sha256=actual_hash[0])

    def normal_foreground(self):
        text = self.shell("dumpsys","activity","activities").stdout
        return parse_normal_foreground(text, getattr(self, "launcher_mode", None))

    def snapshot(self, label):
        need(self.normal_foreground(), "Screenshot refused: exact normal MainActivity not foreground")
        target = self.out / (label+".png")
        with target.open("wb") as stream:
            result = subprocess.run([self.a.adb, "-s", self.a.serial, "exec-out", "screencap", "-p"],
                                    stdout=stream, stderr=subprocess.PIPE, timeout=25)
        with target.open("rb") as stream:
            need(result.returncode == 0 and stream.read(8) == b"\x89PNG\r\n\x1a\n","Screenshot unavailable")
        self.write(label+"-metadata.json",json.dumps({
            "screen": label, "sha256": sha256(target),
            "app_sha256": self.a.sha256, "source_commit":self.a.commit,
            "runtime": self.runtime, "capture": "normal foreground only"
        }, indent=2))

    def starts(self):
        # Test the actual enabled launcher component, not an explicit bypass of
        # the icon aliases. Still require real normal foreground MainActivity.
        raw = self.shell("cmd", "package", "query-activities", "--brief", "--components",
            "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-p", APP).stdout
        self.write("actual-launcher-resolution.txt", raw)
        launched = parse_launcher_query(raw, self.launcher_mode)
        self.record("actual-launcher-resolution", "PASS", component=launched, launcher_mode=self.launcher_mode)
        cold, warm, warm_waits = [], [], []
        for mode in ("cold","warm"):
            for n in range(1,11):
                self.verify_offline()
                if mode == "cold":
                    self.shell("am","force-stop",APP)
                else:
                    self.shell("input","keyevent","KEYCODE_HOME")
                result = self.shell("am","start","-W","-a","android.intent.action.MAIN",
                    "-c","android.intent.category.LAUNCHER","-n",launched,timeout=70,check=False)
                parsed = parse_start(result.stdout,result.returncode,mode,launched)
                # am start -W alone can complete before UI becomes usable. Require
                # exact activity foreground and alive process after two seconds.
                time.sleep(2)
                alive = bool(self.shell("pidof",APP,check=False).stdout.strip()) and self.normal_foreground()
                if not alive:
                    parsed["result"] = "FAIL"
                parsed["foreground_alive_after_2s"] = alive
                self.write(f"{mode}-{n:02}-start.txt",result.stdout+result.stderr)
                status = parsed.pop("result")
                self.record(f"{mode}-launch-{n:02}",status,**parsed)
                if parsed["total_ms"] is not None:
                    (cold if mode=="cold" else warm).append(parsed["total_ms"])
                if mode=="warm" and parsed["wait_ms"] is not None:
                    warm_waits.append(parsed["wait_ms"])
                need(status=="PASS", f"{mode} launch {n} failed (not running subsequent interactions)")
            self.snapshot(f"launch-{mode}-10")
        self.record("startup-timings", "PASS", cold_total_ms=cold, warm_total_ms=warm,
                    cold_p50_total_ms=statistics.median(cold),
                    warm_p50_total_ms=statistics.median(warm) if warm else None,
                    warm_wait_ms=warm_waits,
                    warm_p50_wait_ms=statistics.median(warm_waits) if warm_waits else None,
                    warm_total_time_measurements=len(warm),
                    note="Warm task reuse can omit TotalTime. WaitTime is reported separately, not substituted.")

    def evidence_names(self):
        # Scoped synthetic evidence directory only. Exclude all existing names
        # before every instrumentation invocation so old screenshots/metrics
        # cannot be accidentally attributed to the new tested APK.
        return set(self.shell("run-as",APP,"ls","-1","files/qa-evidence",check=False).stdout.splitlines())

    def collect_screens(self, selector, logs, existing):
        fresh = self.evidence_names() - existing
        names = set(re.findall(r"PARALLAX_QA_SCREENSHOT\s+([0-9a-f-]{36}-[a-z0-9-]+\.png)", logs))
        listing = sorted(fresh)
        for name in sorted((names | fresh) & fresh):
            if not SAFE_SCREENSHOT.fullmatch(name):
                continue
            destination = self.out / ("native-"+name)
            if destination.exists():
                continue
            metadata_name = name.removesuffix(".png")+".json"
            if metadata_name not in fresh:
                self.record("screenshot-metadata-"+name,"BLOCKED",reason="No fresh per-frame normal-only metadata; refused reading PNG")
                continue
            metadata = self.adb("exec-out","run-as",APP,"cat","files/qa-evidence/"+metadata_name,check=False)
            try:
                observed = json.loads(metadata.stdout)
                need(metadata.returncode == 0 and isinstance(observed,dict) and observed.get("normalActivityOnly") is True,
                     "Unverified screenshot state")
            except (ValueError,RuntimeError):
                self.record("screenshot-metadata-"+name,"BLOCKED",reason="Missing verified normal-only metadata; refused reading PNG")
                continue
            with destination.open("wb") as stream:
                r = subprocess.run([self.a.adb, "-s", self.a.serial, "exec-out", "run-as",APP,"cat",
                                    "files/qa-evidence/"+name],stdout=stream,stderr=subprocess.PIPE,timeout=25)
            with destination.open("rb") as stream:
                if r.returncode or stream.read(8)!=b"\x89PNG\r\n\x1a\n":
                    destination.unlink(missing_ok=True)
                    self.record("screenshot-transfer-"+name,"BLOCKED",reason="Not a valid PNG")
                    continue
            self.write("native-"+name+".json",json.dumps({
                "screen": name, "test_selector":selector, "sha256":sha256(destination),
                "app_sha256":self.a.sha256,"source_commit":self.a.commit,"runtime":self.runtime,
                "observed_frame":observed
            },indent=2))
        collected = {}
        method = selector.split("#")[-1].lower()
        for name in listing:
            match = SAFE_METRIC.fullmatch(name)
            glass = selector.endswith(".GlassAcceptanceTest") or "GlassAcceptanceTest#" in selector
            special_glass = glass and (SAFE_GLASS_PIXELS.fullmatch(name) or SAFE_GLASS_FRAME.fullmatch(name))
            if not special_glass and (not match or ("-"+method+"-") not in name):
                continue
            destination = self.out / ("native-"+name)
            if destination.exists():
                continue
            metric = self.adb("exec-out","run-as",APP,"cat","files/qa-evidence/"+name,check=False)
            if metric.returncode == 0:
                destination.write_text(metric.stdout)
                if special_glass:
                    if SAFE_GLASS_FRAME.fullmatch(name): collected["gfxinfo"] = metric.stdout
                    else: self.record("glass-pixel-evidence-"+name,"PASS",sha256=sha256(destination),note="Evidence captured; pixel test status remains authoritative")
                else: collected[match.group(1)] = metric.stdout
        return collected

    def suite(self, selector, comparison=False, motion_repeat=None):
        self.verify_offline()
        existing = self.evidence_names()
        label = ("comparison-" if comparison else "") + selector.replace(APP+".","").replace("#","-")
        if motion_repeat is not None: label = "motion-repeat-%02d-" % motion_repeat + label
        self.shell("dumpsys","gfxinfo",APP,"reset",check=False)
        args=["am","instrument","-w","-r","-e","class",selector,"-e","parallaxCloudQA","true"]
        if comparison:
            args+=["-e","parallaxComparison","true"]
        if selector == APP + ".IdentitySettingsAcceptanceTest" or selector.startswith(APP + ".IdentitySettingsAcceptanceTest#"):
            # Only after exact AVD/QEMU + offline guards already passed. The
            # native fixture restores the previous launcher alias and prefs.
            args+=["-e","parallaxLauncherFixture","true"]
        result = self.shell(*args,RUNNER,timeout=600,check=False)
        log = result.stdout+result.stderr
        self.write(label+"-instrumentation.txt",log)
        status = parse_instrumentation(log,result.returncode,full_class="#" not in selector)
        state = status.pop("result")
        self.record(label,state,comparison_only=comparison or motion_repeat is not None,motion_repeat=motion_repeat,**status)
        live = self.collect_screens(selector,log,existing)
        frame = live.get("gfxinfo") or self.shell("dumpsys","gfxinfo",APP,"framestats",check=False).stdout
        self.write(label+"-framestats.txt",frame)
        stats = framestats(frame)
        self.record(label+"-frame-data","PASS" if stats["valid_frames"] else "BLOCKED",
                    timing="in-process-target-alive" if "gfxinfo" in live else "after-instrumentation-fallback",**stats)
        memory = live.get("memory") or self.shell("dumpsys","meminfo",APP,check=False).stdout
        self.write(label+"-memory.txt",memory)
        renderer = live.get("renderer") or self.shell("ps","-A","-o","PID,PPID,NAME",check=False).stdout
        self.write(label+"-renderer-processes.txt",renderer)
        if selector.startswith(CLASS+"#"):
            self.record(label+"-alive-memory-renderer","PASS" if live.get("memory") and live.get("renderer") else "BLOCKED",
                        timing="in-process-target-alive" if live.get("memory") and live.get("renderer") else "after-instrumentation-fallback")
        self.verify_offline()

    def logs(self):
        if self.log_start is None:
            return
        # Do NOT clear global logs. Scope from the test's starting timestamp;
        # dedicated emulator contains only synthetic state. Keep crash records
        # and package-specific exit-info; no full user-data dump.
        crash = self.adb("logcat","-d","-b","crash","-v","threadtime","-T",self.log_start,check=False)
        self.write("crash-buffer-since-start.txt",crash.stdout+crash.stderr)
        exits = self.shell("dumpsys","activity","exit-info",APP,check=False)
        self.write("package-exit-info.txt",exits.stdout)
        events = self.adb("logcat","-d","-b","events","-v","threadtime","-T",self.log_start,
                          "am_anr:I","am_crash:I","*:S",check=False)
        self.write("anr-crash-events-since-start.txt",events.stdout+events.stderr)
        if crash.returncode or exits.returncode or events.returncode:
            self.record("crash-log-collection","BLOCKED",reason="Log or exit-info collection unavailable")
        elif re.search(re.escape(APP)+r"(?::[\w.]+)?\b",crash.stdout+"\n"+events.stdout):
            self.record("crash-log-collection","FAIL",reason="Candidate package mentioned in session crash/ANR log; inspect raw output")
        else:
            self.record("crash-log-collection","PASS",note="No candidate package in crash/ANR buffers since start; inspect exit-info for renderer details")

    def run(self):
        need(not self.out.exists(),"Report directory already exists; refuse overwrite")
        self.out.mkdir(parents=True)
        try:
            self.preflight()
            cert = self.artifact(self.a.apk,self.a.sha256,APP)
            cert_test = self.artifact(self.a.test_apk,self.a.test_sha256,TEST,test=True)
            # Android test instrumentation for a private app must share signing identity.
            need(cert == cert_test,"App/test signing certificates differ; instrumentation refused")
            self.install(self.a.apk,APP,cert)
            self.install(self.a.test_apk,TEST,cert_test)
            self.starts()
            if self.a.baseline_reference:
                for selector in COMPARISON:
                    self.suite(selector,comparison=True)
                self.record("baseline-only","BLOCKED",reason="Reference for comparison, not candidate gate; older tests do not collect in-process metrics")
            else:
                priority = REPAIR_PRIORITY if self.a.repair_priority else ()
                for selector in priority:
                    self.suite(selector)
                targets=() if self.a.stage=="startup" else (P0_EARLY if self.a.stage=="p0" else (self.a.only or METHODS))
                for method in targets:
                    self.suite(CLASS+"#"+method)
                if self.a.comparison_legacy:
                    for selector in COMPARISON:
                        self.suite(selector,comparison=True)
                if self.a.full_legacy:
                    for selector in LEGACY:
                        if selector not in priority:
                            self.suite(selector)
                else:
                    self.record("legacy-regression-suite","BLOCKED",reason="Not requested; use --full-legacy for complete recorded class results")
                if self.a.only or self.a.stage!="complete":
                    self.record("complete-new-suite","BLOCKED",reason="Targeted stage/method subset only; no release acceptance")
            for n in range(1, self.a.motion_repetitions + 1):
                self.suite(CLASS+"#actionBoundsAndRepeatableMotionWorkload",motion_repeat=n)
            self.record("manual-visual-security-coverage","BLOCKED",
                reason="Independent screenshot/trace review, true transport/TLS and private same-origin storage tests remain separate gates")
        except Exception as error:
            self.record("execution-stop","FAIL",reason=str(error))
        finally:
            try:
                self.logs()
            except Exception as error:
                self.record("crash-log-collection","BLOCKED",reason=str(error))
            self.save_results()
        return 0 if all(r["result"]=="PASS" for r in self.results) else 1


def main():
    p=parser()
    a=p.parse_args()
    if a.self_test:
        need(not a.execute,"--self-test cannot be combined with --execute")
        self_test()
        return 0
    if not a.execute:
        print("DRY RUN — no tools, device access, install or build performed.")
        print("Specify --execute, exact serial and AVD name, --ack-disposable, verified APK hashes,")
        print("source commit and fresh report directory; already-offline disposable AVD required.")
        print("Planned: provenance/signatures/install/hash → 10 cold + 10 warm launches →")
        print("each named synthetic interaction suite + app framestats, memory, renderer/log evidence.")
        print("No release gate passes from this dry run.")
        print("\nNew methods:\n  " + "\n  ".join(METHODS))
        return 0
    pure_arguments(a)
    return Run(a).run()


if __name__=="__main__":
    try:
        sys.exit(main())
    except (RuntimeError,AssertionError,OSError) as error:
        print(f"REFUSED/FAILED: {error}",file=sys.stderr)
        sys.exit(2)

#!/usr/bin/env python3
"""Check packaged component boundaries and the intended debug/release signature state."""
import argparse
from pathlib import Path
import re
import subprocess
import zipfile


def output(*args):
    return subprocess.check_output(args, text=True)


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def check(build_tools, apk, debug):
    package = "com.shomer.phone" + (".debug" if debug else "")
    permission = package + ".permission.CALL_SETTINGS"
    with zipfile.ZipFile(apk) as archive:
        require(archive.testzip() is None, f"{apk}: damaged ZIP")
    aapt = str(build_tools / "aapt")
    tree = output(aapt, "dump", "xmltree", str(apk), "AndroidManifest.xml")
    badging = output(aapt, "dump", "badging", str(apk))
    require(f"package: name='{package}' " in badging, f"{apk}: wrong package")
    require('="android.intent.action.CALL"' not in tree, f"{apk}: unexpected CALL intent filter")
    nodes = []
    stack = []
    for line in tree.splitlines():
        indent = len(line) - len(line.lstrip())
        if match := re.match(r"\s*E: ([\w-]+)", line):
            while stack and stack[-1][0] >= indent:
                stack.pop()
            element = (indent, match[1], {}, [])
            if stack:
                stack[-1][3].append(element)
            stack.append(element)
            nodes.append(element)
        elif stack and (match := re.match(r"\s*A: ([a-zA-Z:]+)(?:\(0x[0-9a-f]+\))?=(.*)", line)):
            stack[-1][2][match[1]] = match[2].split(" (Raw:", 1)[0].strip('"')

    def node(kind, name=None):
        matches = [n for n in nodes if n[1] == kind and (name is None or n[2].get("android:name") == name)]
        require(len(matches) == 1, f"{apk}: missing or duplicate {kind} {name or ''}")
        return matches[0]

    def attr(element, key, expected):
        values = element[2]
        require(values.get("android:" + key) == expected, f"{apk}: wrong {key} on {element[1]} {values.get('android:name', '')}")

    namespace = "com.shomer.phone."
    false, true = "(type 0x12)0x0", "(type 0x12)0xffffffff"
    for name in ("DialerActivity", "CallActivity", "MissedCallActionActivity", "CallBackActionActivity"):
        attr(node("activity", namespace + "activities." + name), "exported", false)
    for name in ("CallBackLaterReceiver", "CallBackBootReceiver", "CallActionReceiver", "MissedCallDismissReceiver"):
        attr(node("receiver", namespace + "receivers." + name), "exported", false)
    attr(node("receiver", namespace + "receivers.MissedCallReceiver"),
         "permission", "android.permission.MODIFY_PHONE_STATE")
    attr(node("service", namespace + "services.RecorderService"), "exported", false)
    attr(node("application"), "allowBackup", false)
    attr(node("activity", namespace + "activities.DialpadActivity"), "exported", true)
    provider = node("provider", namespace + "providers.CallSettingsProvider")
    attr(provider, "authorities", package + ".settings")
    attr(provider, "permission", permission)
    alias = node("activity-alias", namespace + "activities.SpeedDialFromSettings")
    attr(alias, "permission", permission)
    attr(node("permission", permission), "protectionLevel", "(type 0x11)0x12")
    signer = subprocess.run([str(build_tools / "apksigner"), "verify", "--verbose", str(apk)],
                            text=True, capture_output=True)
    if debug:
        require(signer.returncode == 0, f"{apk}: debug signature not verified: {signer.stderr.strip()}")
    else:
        evidence = (signer.stdout + signer.stderr).lower()
        require(signer.returncode != 0 and ("no signatures" in evidence or "missing meta-inf/manifest.mf" in evidence),
                f"{apk}: release was not proven unsigned: {evidence.strip()}")
    print(f"{apk.name}: package, manifest, ZIP, and signature state verified")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("build_tools", type=Path)
    parser.add_argument("debug", type=Path)
    parser.add_argument("release", type=Path)
    args = parser.parse_args()
    check(args.build_tools, args.debug, True)
    check(args.build_tools, args.release, False)

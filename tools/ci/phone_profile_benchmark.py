"""Directional A/B measurement on the existing disposable API30 Phone harness.

Install exact optimized retained test APKs, never debug/capture APKs, use one
wiped radio-disabled emulator and one immutable synthetic provider dataset. No
production key, call, STATUS request, network or attached physical device.
"""
import csv
import hashlib
import os
import re
import statistics
import subprocess
import time
from pathlib import Path

from android_smoke import (PACKAGE, shell, adb, key, wait_until, resource, shows,
                           has_number, add_accountless_contact, settle_home,
                           wait_for_default_dialer)

assert PACKAGE == "com.shomer.phone"
assert os.environ.get("ANDROID_SERIAL") == "emulator-5554"
assert os.environ.get("SHOMER_PROFILE_BENCHMARK") == "1"
assert shell("getprop", "ro.build.version.sdk") == "30"
assert shell("getprop", "ro.kernel.qemu") == "1"
assert shell("getprop", "ro.build.type") in ("eng", "userdebug")
assert shell("getprop", "ro.hardware") in ("ranchu", "goldfish")
assert shell("id", "-u") == "0"
assert shell("settings", "get", "global", "mobile_data") == "0"
assert shell("settings", "get", "global", "wifi_on") == "0"
assert not shell("pm path " + PACKAGE + " || true").startswith("package:"), "Must start with no Phone installed"

TARGET_NAME = "Profile Alpha"
TARGET = "2025550107"
QUERY = "0107"
INPUTS = Path(os.environ["QA_INPUTS"])
ARTIFACT = Path(os.environ["RUNNER_TEMP"]) / "phone-profile-benchmark"
ARTIFACT.mkdir(exist_ok=True)
RECEIVER = PACKAGE + "/androidx.profileinstaller.ProfileInstallReceiver"
APKS = {"old": INPUTS / "baseline-old.apk", "candidate": INPUTS / "release-test.apk"}


def pid():
    # pidof exits nonzero if there is no process, so check using a shell guard.
    return shell("pidof " + PACKAGE + " || true")


def dexopt(label):
    output = shell("dumpsys", "package", "dexopt")
    match = re.search(r"(?m)^\s*\[" + re.escape(PACKAGE) + r"\]\s*$", output)
    assert match, "Phone missing from package dexopt report"
    block = re.split(r"(?m)^\s*\[[a-zA-Z][a-zA-Z0-9_.]+\]\s*$", output[match.end():], maxsplit=1)[0]
    (ARTIFACT / (label + "-dexopt.txt")).write_text(block)
    states = re.findall(r"\[status=([^\]]+)\]", block)
    assert states, block
    return states


def compile_with(*args):
    output = subprocess.check_output(("adb", "shell", "cmd", "package", "compile", *args, PACKAGE), text=True, timeout=180)
    assert "Success" in output, output


def profile_mode(mode, label):
    # Role assignment may itself warm the process, so reset compilation
    # before every measured user-visible start. No claim of untouched OS cache.
    shell("am", "force-stop", PACKAGE)
    assert not pid()
    compile_with("--reset")
    if mode == "partial":
        install = shell("am", "broadcast", "-a", "androidx.profileinstaller.action.INSTALL_PROFILE", "-n", RECEIVER)
        (ARTIFACT / (label + "-install.txt")).write_text(install)
        assert re.search(r"\bresult=1\b", install), install
        shell("am", "force-stop", PACKAGE)
        compile_with("-f", "-m", "speed-profile")
        assert set(dexopt(label)) == {"speed-profile"}
    else:
        # APK-only: no forced profile install or AOT. The shipped initializer
        # is allowed to run normally on the following first UI launch.
        assert set(dexopt(label)) <= {"verify", "extract", "run-from-apk", "run-from-vdex"}, "Unexpected compiled APK-only start"
    assert not pid()


def seed():
    contacts = [(TARGET_NAME, TARGET)] + [(f"Profile Fixture {i:02d}", f"20255501{i+20:02d}") for i in range(12)]
    for name, number in contacts:
        add_accountless_contact(name, number)
    now = int(shell("date", "+%s")) * 1000
    for index in range(30):
        _, number = contacts[index % len(contacts)]
        shell("su", "0", "content", "insert", "--uri", "content://call_log/calls",
              "--bind", "number:s:" + number, "--bind", f"date:l:{now - index * 10000}",
              "--bind", "type:i:1", "--bind", "duration:i:20", "--bind", "presentation:i:1", "--bind", "new:i:0")
    print("PASS single immutable synthetic contacts and call history fixture", flush=True)


def launch_named():
    tick = time.monotonic_ns()
    out = shell("am", "start", "-W", "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.LAUNCHER", "-n",
                PACKAGE + "/com.shomer.phone.activities.SplashActivity.Green")
    assert "Status: ok" in out and "Error:" not in out, out
    total = re.search(r"(?m)^TotalTime: (\d+)$", out)
    # Preserve both initial-display platform timing and content-ready
    # host-sampling time. Warm reused tasks may not report TotalTime.
    wait_until("actual named recent call", named, seconds=45)
    return (int(total.group(1)) if total else None, ms_since(tick))


def named(ui):
    return any(row.get("text") == TARGET_NAME for row in resource(ui, "item_recents_name"))


def ms_since(tick):
    return round((time.monotonic_ns() - tick) / 1_000_000, 3)


def pss(label):
    output = shell("dumpsys", "meminfo", PACKAGE)
    (ARTIFACT / (label + "-meminfo.txt")).write_text(output)
    match = re.search(r"(?m)^\s*TOTAL PSS:\s+(\d+)", output)
    if not match:
        match = re.search(r"(?m)^\s*TOTAL\s+(\d+)\s+\d+", output)
    assert match and int(match.group(1)) > 0, output
    return int(match.group(1))


def measure(kind, mode, label):
    apk = APKS[kind]
    assert apk.is_file()
    assert not shell("pm path " + PACKAGE + " || true").startswith("package:")
    installed = False
    try:
        assert "Success" in adb("install", "-g", str(apk))
        installed = True
        shell("cmd", "role", "add-role-holder", "android.app.role.DIALER", PACKAGE)
        wait_for_default_dialer()
        for permission in ("READ_CONTACTS", "READ_CALL_LOG"):
            shell("pm", "grant", PACKAGE, "android.permission." + permission)
        profile_mode(mode, label)
        cold_total, cold_named = launch_named()
        assert cold_total is not None and cold_total > 0
        process = pid()
        assert re.fullmatch(r"\d+", process), process
        time.sleep(3)
        cold_pss = pss(label + "-cold")
        settle_home()
        assert pid() == process, "Warm-cache scenario lost process at Home"
        _, warm_named = launch_named()
        assert pid() == process, "Warm-cache scenario replaced process on reentry"
        start = time.monotonic_ns()
        key("SOFT_RIGHT")
        wait_until("actual empty dialpad", lambda u: has_number(u, ""))
        dial_open = ms_since(start)
        start = time.monotonic_ns()
        for digit in QUERY:
            key(digit)
        wait_until("actual indexed dialpad result", lambda ui: has_number(ui, QUERY)
                   and resource(ui, "dialpad_list") and shows(ui, TARGET_NAME))
        query_time = ms_since(start)
        for _ in QUERY:
            key("DEL")
        wait_until("actual empty dialpad before Back", lambda ui: has_number(ui, ""))
        start = time.monotonic_ns()
        key("BACK")
        wait_until("named recents retained after Dialpad Back", named)
        recents_return = ms_since(start)
        assert pid() == process, "Warm-cache scenario replaced process on Back"
        time.sleep(3)
        warm_pss = pss(label + "-warm")
        return dict(kind=kind, mode=mode, label=label, cold_total_ms=cold_total,
                    cold_named_ms=cold_named, cold_pss_kib=cold_pss,
                    warm_named_ms=warm_named, dial_open_ms=dial_open,
                    query_ms=query_time, recents_return_ms=recents_return, warm_pss_kib=warm_pss)
    finally:
        # Only the package just installed by this harness, on a guarded wiped
        # emulator; uninstall removes profile/data, not provider fixtures.
        if installed:
            assert "Success" in adb("uninstall", PACKAGE)


def main():
    hashes = {kind: hashlib.sha256(path.read_bytes()).hexdigest() for kind, path in APKS.items()}
    assert hashes["old"] == "28ca8ee620f72adbddd1af903141f2ebfab65f1bf0519a23264fc37e5e089b00"
    assert hashes["old"] != hashes["candidate"]
    (ARTIFACT / "apk-sha256.txt").write_text("".join(f"{digest} {kind}\n" for kind, digest in hashes.items()))
    seed()
    samples = []
    # Balanced alternating sequences (ABBA then BAAB). Report modes
    # separately; do not conflate post-profile compilation with APK-only.
    for mode, order in (("apk-only", ("old", "candidate", "candidate", "old", "old", "candidate")),
                        ("partial", ("candidate", "old", "old", "candidate", "candidate", "old"))):
        for index, kind in enumerate(order, 1):
            sample = measure(kind, mode, f"{mode}-{index}-{kind}")
            samples.append(sample)
            print(sample, flush=True)
            with (ARTIFACT / "samples.csv").open("w") as out:
                writer = csv.DictWriter(out, fieldnames=list(samples[0]))
                writer.writeheader()
                writer.writerows(samples)
    lines = ["Directional Android11 x86_64 emulator timings; NOT Flip2 hardware latency.", 
             "Fresh APK-only user launch follows role assignment and reset; it is not a pristine OS-cache test.",
             "Warm measurements include adb/accessibility sampling overhead. PSS is sampled at 3s settle."]
    for mode in ("apk-only", "partial"):
        for kind in ("old", "candidate"):
            group = [sample for sample in samples if sample["kind"] == kind and sample["mode"] == mode]
            assert len(group) == 3
            for metric in [m for m in group[0] if m.endswith(("_ms", "_kib"))]:
                values = [sample[metric] for sample in group]
                lines.append(f"{mode} {kind} {metric}: median={statistics.median(values)} range={min(values)}..{max(values)} n={len(values)}")
    report = "\n".join(lines) + "\n"
    (ARTIFACT / "summary.txt").write_text(report)
    print(report, flush=True)


if __name__ == "__main__":
    main()

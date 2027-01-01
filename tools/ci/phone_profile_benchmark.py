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
import tempfile
import zipfile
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
    reasons = re.findall(r"\[reason=([^\]]+)\]", block)
    assert states, block
    return states, reasons


def profile_sizes():
    sizes = []
    for folder in ("cur/0", "ref"):
        path = f"/data/misc/profiles/{folder}/{PACKAGE}/primary.prof"
        size = shell(f"if test -f {path}; then stat -c %s {path}; else echo 0; fi")
        assert re.fullmatch(r"\d+", size), size
        sizes.append(int(size))
    return tuple(sizes)


def compiler_snapshot(label):
    states, reasons = dexopt(label)
    current, reference = profile_sizes()
    return {"compiler": "|".join(states), "reason": "|".join(reasons) or "not-reported",
            "current_bytes": current, "reference_bytes": reference}


def install_dm(apk, kind):
    # Exact packaged binary metadata, matching base.apk/base.dm stems.
    dm = ARTIFACT / (kind + ".dm")
    with zipfile.ZipFile(apk) as source, zipfile.ZipFile(dm, "w", compression=zipfile.ZIP_DEFLATED) as target:
        for src, dest in (("assets/dexopt/baseline.prof", "primary.prof"),
                          ("assets/dexopt/baseline.profm", "primary.profm")):
            data = source.read(src)
            assert data
            target.writestr(dest, data)
    with zipfile.ZipFile(apk) as source, zipfile.ZipFile(dm) as check:
        assert set(check.namelist()) == {"primary.prof", "primary.profm"}
        assert check.read("primary.prof") == source.read("assets/dexopt/baseline.prof")
        assert check.read("primary.profm") == source.read("assets/dexopt/baseline.profm")
    with tempfile.TemporaryDirectory(prefix="phone-dm-") as temporary:
        target_apk = Path(temporary) / "base.apk"
        target_dm = Path(temporary) / "base.dm"
        target_apk.write_bytes(apk.read_bytes())
        target_dm.write_bytes(dm.read_bytes())
        result = subprocess.check_output(("adb", "install-multiple", "-g", str(target_apk),
                                          str(target_dm)), text=True, timeout=180)
        assert "Success" in result, result


def assert_matched(snapshot):
    assert snapshot["compiler"] == "speed-profile" and snapshot["reason"] == "install-dm", snapshot
    assert snapshot["reference_bytes"] > 0, snapshot


def profile_mode(mode, label):
    shell("am", "force-stop", PACKAGE)
    assert not pid()
    if mode == "install-dm":
        # Same initializer skip in both arms, no forced compilation.
        skip = shell("am", "broadcast", "-a", "androidx.profileinstaller.action.SKIP_FILE", "-n", RECEIVER,
                     "--es", "EXTRA_SKIP_FILE_OPERATION", "WRITE_SKIP_FILE")
        (ARTIFACT / (label + "-skip.txt")).write_text(skip)
        assert re.search(r"\bresult=10\b", skip), skip
        shell("am", "force-stop", PACKAGE)
    snapshot = compiler_snapshot(label + "-before")
    if mode == "install-dm":
        assert_matched(snapshot)
        base = shell("pm", "path", PACKAGE).removeprefix("package:")
        assert base.startswith("/data/app/") and base.endswith("/base.apk") and "\n" not in base
        ref = f"/data/misc/profiles/ref/{PACKAGE}/primary.prof"
        dump = shell("profman", "--dump-classes-and-methods", "--profile-file=" + ref, "--apk=" + base)
        methods = sum(bool(re.match(r"^[HSP]+L[^;]+;->", line)) for line in dump.splitlines())
        assert methods > 0, "No actual reference ART methods for installed exact APK"
        (ARTIFACT / (label + "-installed-reference.txt")).write_text(dump + "\n")
        print(f"{label}: {methods} verified reference-profile method rules", flush=True)
    else:
        assert not snapshot["reason"].endswith("-dm"), snapshot
    assert not pid()
    return snapshot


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
        if mode == "install-dm":
            install_dm(apk, kind)
        else:
            assert "Success" in adb("install", "-g", str(apk))
        installed = True
        shell("cmd", "role", "add-role-holder", "android.app.role.DIALER", PACKAGE)
        wait_for_default_dialer()
        for permission in ("READ_CONTACTS", "READ_CALL_LOG"):
            shell("pm", "grant", PACKAGE, "android.permission." + permission)
        before = profile_mode(mode, label)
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
        after = compiler_snapshot(label + "-after")
        if mode == "install-dm":
            assert_matched(after)
        return dict(kind=kind, mode=mode, label=label, cold_total_ms=cold_total,
                    cold_named_ms=cold_named, cold_pss_kib=cold_pss,
                    warm_named_ms=warm_named, dial_open_ms=dial_open,
                    query_ms=query_time, recents_return_ms=recents_return, warm_pss_kib=warm_pss,
                    **{f"before_{k}": v for k, v in before.items()},
                    **{f"after_{k}": v for k, v in after.items()})
    finally:
        # Only the package just installed by this harness, on a guarded wiped
        # emulator; uninstall removes profile/data, not provider fixtures.
        if installed:
            assert "Success" in adb("uninstall", PACKAGE)


def main():
    hashes = {kind: hashlib.sha256(path.read_bytes()).hexdigest() for kind, path in APKS.items()}
    assert hashes["old"] == "28ca8ee620f72adbddd1af903141f2ebfab65f1bf0519a23264fc37e5e089b00"
    assert hashes["candidate"] == "7965d669f86e02d036096aaaf0f3aff70f6de4d5e41d4ac959a5d584912716a6"
    (ARTIFACT / "apk-sha256.txt").write_text("".join(f"{digest} {kind}\n" for kind, digest in hashes.items()))
    seed()
    samples = []
    # Counterbalanced alternating sequences. Report modes
    # separately; do not conflate post-profile compilation with APK-only.
    phase = os.environ.get("SHOMER_PROFILE_BENCHMARK_PHASE", "both")
    assert phase in ("both", "install-dm")
    schedule = [("install-dm", ("candidate", "old", "old", "candidate", "candidate", "old"))]
    if phase == "both":
        schedule.insert(0, ("apk-only", ("old", "candidate", "candidate", "old", "old", "candidate")))
    for mode, order in schedule:
        for index, kind in enumerate(order, 1):
            sample = measure(kind, mode, f"{mode}-{index}-{kind}")
            samples.append(sample)
            print(sample, flush=True)
            with (ARTIFACT / "samples.csv").open("w") as out:
                writer = csv.DictWriter(out, fieldnames=list(samples[0]))
                writer.writeheader()
                writer.writerows(samples)
    lines = ["Directional Android11 x86_64 emulator timings; NOT Flip2 hardware latency.", 
             "Natural APK-only user launch follows fresh APK install and role assignment, no .dm or forced compile/reset. Not a pristine OS-cache test; descriptive only.",
             "Warm measurements include adb/accessibility sampling overhead. PSS is sampled at 3s settle."]
    lines.append("Matched phase: exact packaged .prof/.profm in .dm, Android reason=install-dm, speed-profile and nonempty actual ref.")
    for mode, _ in schedule:
        if mode == "apk-only":
            lines.append("Natural compiler states may vary; do not attribute timing differences solely to the profile.")
        for kind in ("old", "candidate"):
            group = [sample for sample in samples if sample["kind"] == kind and sample["mode"] == mode]
            assert len(group) == 3
            for sample in group:
                lines.append(f"{sample['label']}: before={sample['before_compiler']}/{sample['before_reason']} current={sample['before_current_bytes']} ref={sample['before_reference_bytes']}; after={sample['after_compiler']}/{sample['after_reason']} current={sample['after_current_bytes']} ref={sample['after_reference_bytes']}")
            for metric in [m for m in group[0] if m.endswith(("_ms", "_kib"))]:
                values = [sample[metric] for sample in group]
                lines.append(f"{mode} {kind} {metric}: median={statistics.median(values)} range={min(values)}..{max(values)} n={len(values)}")
    report = "\n".join(lines) + "\n"
    (ARTIFACT / "summary.txt").write_text(report)
    print(report, flush=True)


if __name__ == "__main__":
    main()

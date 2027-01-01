"""Actual Settings/D-pad/export and app-level foreground lifecycle, on wiped Android 11 only."""
import os
import re
import shlex
import sys
import time
from android_smoke import PACKAGE, shell, start, key, shows, wait_until, resource, snapshot, bounds, resumed_activity

assert os.environ.get("ANDROID_SERIAL") == "emulator-5554"
assert shell("getprop", "ro.build.version.sdk") == "30"
assert sys.argv[1] in ("debug", "release")
VERSION = re.search(r"versionName=([^\s]+)", shell("dumpsys", "package", PACKAGE)).group(1)
FILE_PREFIX = f"Phone-voicemail-diagnostics-{VERSION}"
shell("wm", "size", "240x320")
shell("wm", "density", "160")
shell("mkdir", "-p", "/sdcard/Download")
shell("am", "force-stop", PACKAGE)

def open_settings():
    start("-n", PACKAGE + "/com.shomer.phone.activities.SettingsActivity")
    ui = wait_until("Phone settings or restored diagnostic Activity",
                    lambda ui: bool(resource(ui, "settings_voicemail_holder")) or
                    shows(ui, "Settings") or shows(ui, "OK: Refresh report"))
    return shows(ui, "OK: Refresh report")

def open_view(steps=65):
    # The ordinary helper's label-height heuristic rejects a multiline Settings row. Use the
    # exact real row resource and focus state rather than its label geometry; only physical keys.
    seen = set()
    for direction in ("DPAD_DOWN", "DPAD_UP"):
        for _ in range(steps):
            ui = snapshot()
            rows = resource(ui, "settings_voicemail_diagnostics_holder")
            for row in rows:
                state = (row.get("focused"), row.get("selected"), row.get("focusable"))
                if state not in seen:
                    print("Diagnostic Settings row visible; focused/selected/focusable:", state, flush=True)
                    seen.add(state)
                if row.get("focused") == "true" or row.get("selected") == "true":
                    key("DPAD_CENTER")
                    wait_until("diagnostics", lambda ui: shows(ui, "OK: Refresh report") and shows(ui, "Export") and shows(ui, "Back"))
                    print("PASS actual focused Settings row opened with OK", flush=True)
                    return
            key(direction)
            time.sleep(.25)
    raise AssertionError("Diagnostic Settings row was not focused by physical up/down; states " + repr(seen))

def export():
    before = set(shell("ls", "/sdcard/Download").splitlines())
    key("SOFT_LEFT")
    deadline = time.monotonic() + 25
    report = ""
    while time.monotonic() < deadline:
        after = set(shell("ls", "/sdcard/Download").splitlines()) - before
        names = sorted(x for x in after if x.startswith(FILE_PREFIX) and x.endswith(".txt"))
        if names:
            report = shell("cat", shlex.quote("/sdcard/Download/" + names[-1])).strip()
            if "Latest 64 event categories" in report: break
        time.sleep(1)
    for k in (f"Phone {VERSION} voicemail diagnostics", "Phone UI session: open",
              "Default dialer role: yes", "Telecom default matches: yes", "READ_PHONE_STATE: yes",
              "Call-capable accounts:", "Voicemail channel:", "Active own voicemail alerts:",
              "Upstream carrier / radio snapshot (read-only)", "Protected VVM callbacks and filter registration are counted below; upstream radio logs unavailable."):
        assert k in report, (k, report)
    # Real Android APIs yield categories, or an explicit unavailable/empty-SIM result.
    if "Carrier snapshot SIM" in report:
        for k in ("Effective VVM protocol:", "Framework VVM owner:", "Visible protected VVM handler", "Voice radio:", "Data radio:", "Data connection:"):
            assert k in report, (k, report)
    else:
        assert "Active subscription enumeration:" in report, report
    assert "fixture-sim" not in report and "content://" not in report and "fixture-raw-secret-field" not in report, report
    for field in ("VVM_GRAMMAR_SYNC_NM", "VVM_GRAMMAR_SYNC_MBU", "VVM_GRAMMAR_MBOXUPDATE", "VVM_GRAMMAR_STATUS",
                  "VVM_GRAMMAR_UNRECOGNIZED", "VVM_GRAMMAR_OTHER", "VVM_COUNT_MISSING", "VVM_COUNT_INVALID"):
        assert re.search(r"(?m)^" + field + r": \d+$", report), field
    for field in ("MAILBOX_STATUS_REQUESTED", "MAILBOX_STATUS_RECEIVED", "MAILBOX_STATUS_UNVERIFIED_SERVER",
                  "MAILBOX_SMS_PERMISSION_DENIED", "MAILBOX_SMS_SUBMITTED", "MAILBOX_SMS_SENT", "MAILBOX_SMS_SECURITY_DENIED",
                  "MAILBOX_SMS_SEND_FAILED", "MAILBOX_STATUS_TIMEOUT", "MAILBOX_STATUS_LINE_UNAVAILABLE",
                  "MAILBOX_STATUS_LINE_CONFLICT", "MAILBOX_STATUS_LINE_MISMATCH",
                  "MAILBOX_NETWORK_READY", "MAILBOX_TLS_OK", "MAILBOX_AUTH_OK", "MAILBOX_SYNC_OK",
                  "MAILBOX_AUDIO_OK", "MAILBOX_MUTATION_PENDING", "MAILBOX_MUTATION_CONFIRMED"):
        assert re.search(r"(?m)^" + field + r": \d+$", report), field
    assert not re.search(r"fixture-identity|fixture.imsvm.com|fixture-secret", report), report
    return report

def count(report, event):
    match = re.search(r"(?m)^" + event + r": (\d+)$", report)
    assert match, (event, report)
    return int(match.group(1))

open_settings()
open_view()
time.sleep(2)
key("DPAD_DOWN"); key("DPAD_UP"); key("DPAD_CENTER")  # refresh, not manual monitor startup
first_report = export()
assert count(first_report, "FOREGROUND_OPEN") >= 1
assert count(first_report, "OBSERVER_STARTED") >= 1
assert count(first_report, "MAILBOX_STATUS_REQUESTED") == 0
assert count(first_report, "MAILBOX_NETWORK_REQUESTED") == 0
if sys.argv[1] == "debug":
    assert count(first_report, "MAILBOX_STATUS_UNVERIFIED_SERVER") == 1
    assert count(first_report, "MAILBOX_MUTATION_CONFIRMED") == 1
    assert count(first_report, "RECEIVER_ARRIVED") == 1
    assert count(first_report, "ACCOUNT_NOT_REGISTERED") == 1
    assert count(first_report, "PUBLISH_RETURNED") > 0
    # The enrolled-snapshot regression adds two valid NM events (one per SIM)
    # and one explicit zero-count MBU; authenticated snapshot commits themselves
    # are not carrier SMS classifications. Keep exact counts, not lower bounds.
    assert count(first_report, "VVM_GRAMMAR_SYNC_NM") == 9
    assert count(first_report, "VVM_GRAMMAR_SYNC_MBU") == 10
    assert count(first_report, "VVM_GRAMMAR_MBOXUPDATE") == 1
    assert count(first_report, "VVM_GRAMMAR_STATUS") == 2
    assert count(first_report, "VVM_GRAMMAR_UNRECOGNIZED") == 1
    assert count(first_report, "VVM_GRAMMAR_OTHER") == 1
    assert count(first_report, "VVM_COUNT_MISSING") == 6
    assert count(first_report, "VVM_COUNT_INVALID") == 2
    assert count(first_report, "VVM_MBU_MISSING_COMPAT_CLEAR") == 2
    assert count(first_report, "VVM_MBU_MISSING_RETAIN") == 1
    assert count(first_report, "VVM_NM_RESTORED_MISSING_ALERT") == 1
# Ordinary internal activity transition must not create a new observer or close the session.
key("SOFT_RIGHT")
wait_until("settings restored", lambda ui: shows(ui, "Voicemail diagnostics"))
open_view()
same_session = export()
assert count(same_session, "FOREGROUND_OPEN") == count(first_report, "FOREGROUND_OPEN"), same_session
assert count(same_session, "OBSERVER_STARTED") == count(first_report, "OBSERVER_STARTED"), same_session
assert count(same_session, "FOREGROUND_CLOSE") == count(first_report, "FOREGROUND_CLOSE"), same_session
# Reopen after leaving all Phone UI; prior receiver evidence and lifecycle stop must remain in local prefs.
key("HOME")
deadline = time.monotonic() + 15
while PACKAGE in resumed_activity() and time.monotonic() < deadline:
    time.sleep(.3)
assert PACKAGE not in resumed_activity(), "Phone did not leave foreground after Home"
time.sleep(1.5)
if not open_settings():
    open_view()
else:
    print("Resumed existing diagnostic viewer after Home", flush=True)
time.sleep(1)
after_home = export()
assert count(after_home, "FOREGROUND_CLOSE") >= count(same_session, "FOREGROUND_CLOSE") + 1, after_home
assert count(after_home, "FOREGROUND_OPEN") >= count(same_session, "FOREGROUND_OPEN") + 1, after_home
assert count(after_home, "OBSERVER_STARTED") >= count(same_session, "OBSERVER_STARTED") + 1, after_home
assert count(after_home, "OBSERVER_STOPPED") >= count(same_session, "OBSERVER_STOPPED") + 1, after_home
assert count(after_home, "RECEIVER_ARRIVED") >= count(first_report, "RECEIVER_ARRIVED"), after_home
key("SOFT_RIGHT")
print("PASS: automatic app-open observer, keypad Settings/export, no duplicate during internal navigation, lifecycle stop/reopen with persistent counters; " + sys.argv[1], flush=True)

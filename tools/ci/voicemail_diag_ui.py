"""Actual Settings/D-pad/export flow, on wiped Android 11 only; no carrier calls or MWI spoof."""
import os
import sys
import time
from android_smoke import PACKAGE, shell, start, key, shows, wait_until, choose, resource

assert os.environ.get("ANDROID_SERIAL") == "emulator-5554"
assert shell("getprop", "ro.build.version.sdk") == "30"
assert sys.argv[1] in ("debug", "release")
FILE_PREFIX = "Phone-voicemail-diagnostics-0.1.19"
shell("wm", "size", "240x320")
shell("wm", "density", "160")
shell("mkdir", "-p", "/sdcard/Download")
shell("am", "force-stop", PACKAGE)
start("-n", PACKAGE + "/com.shomer.phone.activities.SettingsActivity")
wait_until("Phone settings", lambda ui: bool(resource(ui, "settings_voicemail_holder")) or shows(ui, "Settings"))
choose("Voicemail diagnostics", steps=65)
wait_until("diagnostics", lambda ui: shows(ui, "OK: Start monitor") and shows(ui, "Export") and shows(ui, "Back"))
key("DPAD_CENTER")
# Device may provide no initial MWI or decline registration, but neither may crash or create a real call.
time.sleep(2)
before = set(shell("ls", "/sdcard/Download").splitlines())
key("DPAD_DOWN"); key("DPAD_UP")
key("SOFT_LEFT")
def read_new_export():
    after = set(shell("ls", "/sdcard/Download").splitlines()) - before
    names = sorted(x for x in after if x.startswith(FILE_PREFIX) and x.endswith(".txt"))
    return shell("cat", "/sdcard/Download/" + names[-1]).strip() if names else ""
deadline = time.monotonic() + 25
first_report = ""
while time.monotonic() < deadline:
    first_report = read_new_export()
    if "Latest 64 event categories" in first_report: break
    time.sleep(1)
assert "Phone 0.1.19 voicemail diagnostics" in first_report, first_report
for k in ("Default dialer role: yes", "Telecom default matches: yes", "READ_PHONE_STATE: yes",
          "Call-capable accounts:", "Voicemail channel:", "Active own voicemail alerts:", "OBSERVER_STARTED: 1"):
    assert k in first_report, (k, first_report)
assert "fixture-sim" not in first_report and "content://" not in first_report, first_report
if sys.argv[1] == "debug":
    assert "RECEIVER_ARRIVED: 1" in first_report and "ACCOUNT_NOT_REGISTERED: 1" in first_report, first_report
    assert "PUBLISH_RETURNED: 0" not in first_report, first_report
# Leaving by right softkey must unregister. Reopen from the real existing settings row.
key("SOFT_RIGHT")
wait_until("settings restored", lambda ui: shows(ui, "Voicemail diagnostics"))
choose("Voicemail diagnostics", steps=10)
wait_until("monitor stopped", lambda ui: shows(ui, "OK: Start monitor"))
before = set(shell("ls", "/sdcard/Download").splitlines())
key("SOFT_LEFT")
deadline = time.monotonic() + 25
second_report = ""
while time.monotonic() < deadline:
    second_report = read_new_export()
    if "Latest 64 event categories" in second_report: break
    time.sleep(1)
assert "MWI monitor: stopped" in second_report and "OBSERVER_STOPPED: 1" in second_report, second_report
key("SOFT_RIGHT")
print("PASS: keypad Settings diagnostic, explicit foreground monitor, local redacted export, lifecycle stop; " + sys.argv[1], flush=True)

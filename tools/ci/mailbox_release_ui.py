"""Actual retained optimized release UI path, no eligible VVM3 in the AOSP emulator."""
import time
from android_smoke import PACKAGE, shell, start, key, shows, wait_until, resource, snapshot
assert PACKAGE == "com.shomer.phone"
assert shell("getprop", "ro.build.version.sdk") == "30"
# Platform sees the new requested permission on the exact optimized APK.
assert "android.permission.SEND_SMS" in shell("dumpsys", "package", PACKAGE)
# No real carrier operations on the emulator.
shell("am", "force-stop", PACKAGE)
start("-n", PACKAGE+"/com.shomer.phone.activities.SettingsActivity")
for direction in ("DPAD_DOWN", "DPAD_UP"):
    for _ in range(65):
        ui = snapshot()
        if any(row.get("focused") == "true" or row.get("selected") == "true" for row in resource(ui, "settings_voicemail_holder")):
            key("DPAD_CENTER")
            ui = wait_until("real voicemail dialog", lambda u: shows(u, "Call voicemail"))
            assert not shows(ui, "Carrier mailbox (test)"), ui
            key("BACK")
            print("PASS retained optimized release enters voicemail by actual Settings D-pad; unsupported emulator has dial fallback, no mailbox setup")
            raise SystemExit(0)
        key(direction); time.sleep(.15)
raise AssertionError("Unable to focus real voicemail row")

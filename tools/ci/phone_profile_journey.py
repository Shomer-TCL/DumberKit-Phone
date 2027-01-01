"""Actual Phone entry paths on a wiped, radio-disabled Android 11 AOSP emulator.

No debug-only Activities, no synthetic modem calls, no real voicemail network.
"""
import os
import re
import sys
import time
from android_smoke import (PACKAGE, shell, key, wait_until, resource, snapshot, choose,
                           has_number, shows, add_accountless_contact, content, rows,
                           quoted, launcher, settle_home, default_dialer, wait_for_default_dialer, bounds)

assert PACKAGE == "com.shomer.phone"
assert os.environ.get("ANDROID_SERIAL") == "emulator-5554"
assert os.environ.get("SHOMER_PROFILE_CAPTURE") == "1"
assert shell("getprop", "ro.build.version.sdk") == "30"
assert shell("getprop", "ro.kernel.qemu") == "1"
assert shell("getprop", "ro.build.type") in ("eng", "userdebug")
assert shell("getprop", "ro.hardware") in ("ranchu", "goldfish")
assert shell("settings", "get", "global", "mobile_data") == "0"
assert shell("settings", "get", "global", "wifi_on") == "0"

TARGET_NAME = "Profile Alpha"
TARGET = "2025550107"
QUERY = "0107"
RECEIVER = PACKAGE + "/androidx.profileinstaller.ProfileInstallReceiver"


def launch_cold():
    shell("am", "force-stop", PACKAGE)
    out = shell("am", "start", "-W", "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.LAUNCHER", "-n",
                PACKAGE + "/com.shomer.phone.activities.SplashActivity.Green")
    assert "Status: ok" in out and "Error:" not in out, out
    total = re.search(r"(?m)^TotalTime: (\d+)$", out)
    if total:
        print("capture-only Android TotalTime ms:", total.group(1), flush=True)
    return wait_until("named recent call", lambda ui: resource(ui, "item_recents_name")
                      and shows(ui, TARGET_NAME), seconds=45)


def prepare():
    shell("cmd", "role", "add-role-holder", "android.app.role.DIALER", PACKAGE)
    wait_for_default_dialer()
    for permission in ("READ_CONTACTS", "READ_CALL_LOG"):
        shell("pm", "grant", PACKAGE, "android.permission." + permission)
    # Entirely synthetic NANP 555-01xx fixture numbers; never call them. A named
    # newest call guarantees the actual public-index/recents path is exercised.
    names = [(TARGET_NAME, TARGET)] + [(f"Profile Fixture {i:02d}", f"20255501{i+20:02d}")
                                      for i in range(24)]
    for name, number in names:
        add_accountless_contact(name, number)
    content("update", "--uri", "content://com.android.contacts/contacts",
            "--bind", "starred:i:1", "--where", quoted(f"display_name='{TARGET_NAME}'"))
    now = int(shell("date", "+%s")) * 1000
    for index in range(60):
        _, number = names[index % len(names)]
        shell("su", "0", "content", "insert", "--uri", "content://call_log/calls",
              "--bind", "number:s:" + quoted(number), "--bind", f"date:l:{now - index * 10000}",
              "--bind", "type:i:1", "--bind", "duration:i:20", "--bind", "presentation:i:1",
              "--bind", "new:i:0")
    # Let one-time permission setup complete before resetting ART state.
    launch_cold()
    shell("am", "force-stop", PACKAGE)
    print("PASS synthetic contacts and call history ready", flush=True)


def selected_recent(ui):
    # A named row's two-line card may exceed highlighted()'s generic 3x
    # label-height heuristic; assert the actual focused recent holder instead.
    for label in resource(ui, "item_recents_name"):
        if label.get("text") != TARGET_NAME or not bounds(label):
            continue
        left, top, right, bottom = bounds(label)
        for holder in resource(ui, "item_recents_holder"):
            if holder.get("focused") != "true" or not bounds(holder):
                continue
            l, t, r, b = bounds(holder)
            if l <= (left + right) // 2 <= r and t <= (top + bottom) // 2 <= b:
                return True
    return False


def collect_cycle():
    launch_cold()
    # The first real focused recent row has a known caller. Its OK opens
    # options, never a call; select the read-only number-history action.
    # Main can preserve focus on its toolbar or filter strip after cold start.
    # MainActivity's actual DOWN transitions are toolbar -> filter -> first row.
    for direction in ("DPAD_DOWN", "DPAD_UP", "DPAD_DOWN"):
        for _ in range(7):
            if selected_recent(snapshot()):
                break
            key(direction)
            time.sleep(.2)
        else:
            continue
        break
    wait_until("selected named recent call", selected_recent, seconds=8)
    key("DPAD_CENTER")
    wait_until("number history action", lambda ui: shows(ui, "All calls with this number"))
    choose("All calls with this number", steps=18)
    wait_until("exact three-call number history", lambda ui: resource(ui, "number_history_list")
               and any(row.get("text", "").startswith("3 calls, talk time")
                       for row in resource(ui, "number_history_summary")))
    key("BACK")
    wait_until("returned named recent call", lambda ui: resource(ui, "item_recents_name") and shows(ui, TARGET_NAME))
    for _ in range(4):
        key("DPAD_DOWN")
    for _ in range(4):
        key("DPAD_UP")

    # Open the actual Phone menu; contacts and favorites use the current index.
    key("MENU")
    wait_until("Phone Contacts action", lambda ui: shows(ui, "Contacts"))
    choose("Contacts", steps=18)
    wait_until("visible public contacts", lambda ui: resource(ui, "contacts_fragment") and shows(ui, TARGET_NAME))
    for _ in range(5):
        key("DPAD_DOWN")
    settle_home()
    launcher()
    wait_until("warm named recents", lambda ui: resource(ui, "item_recents_name") and shows(ui, TARGET_NAME))
    key("MENU")
    wait_until("Phone Favorites action", lambda ui: shows(ui, "Favorites"))
    choose("Favorites", steps=18)
    wait_until("visible favorite", lambda ui: resource(ui, "favorites_fragment") and shows(ui, TARGET_NAME))
    settle_home()
    launcher()
    wait_until("warm named recents after Favorites", lambda ui: resource(ui, "item_recents_name") and shows(ui, TARGET_NAME))

    # Warm dialpad search sequence, without sending a call.
    key("SOFT_RIGHT")
    wait_until("empty dialpad", lambda ui: has_number(ui, ""))
    for digit in QUERY:
        key(digit)
    wait_until("exact dialpad result", lambda ui: has_number(ui, QUERY)
               and resource(ui, "dialpad_list") and shows(ui, TARGET_NAME))
    for _ in QUERY:
        key("DEL")
    wait_until("empty dialpad before Back", lambda ui: has_number(ui, ""))
    key("BACK")
    wait_until("warm recents after dialpad", lambda ui: resource(ui, "item_recents_name") and shows(ui, TARGET_NAME))

    # Production VVM toolbar path only. AOSP has no eligible VVM3 mailbox;
    # never send STATUS, dial voicemail, or fetch data. Capture actual UI.
    for _ in range(5):
        key("DPAD_UP")
    for _ in range(7):
        ui = snapshot()
        if any(row.get("focused") == "true" for row in resource(ui, "main_voicemail")):
            key("DPAD_CENTER")
            wait_until("real voicemail inbox fallback", lambda u: shows(u, "Visual Voicemail unavailable"))
            key("BACK")
            break
        key("DPAD_RIGHT")
    else:
        raise AssertionError("Voicemail toolbar is not keypad-reachable")
    # Give ART time to record and synchronize actual profile observations.
    time.sleep(6)
    result = shell("am", "broadcast", "-a", "androidx.profileinstaller.action.SAVE_PROFILE", "-n", RECEIVER)
    assert "result=12" in result, result
    time.sleep(2)
    shell("am", "force-stop", PACKAGE)
    print("PASS profile capture journey: real startup, named Recents, exact history, Contacts, warm dialpad and voicemail entry", flush=True)


if __name__ == "__main__":
    assert len(sys.argv) == 2 and sys.argv[1] in ("prepare", "cycle")
    (prepare if sys.argv[1] == "prepare" else collect_cycle)()

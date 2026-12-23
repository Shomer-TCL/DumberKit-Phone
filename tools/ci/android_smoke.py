"""Black-box Android 11 smoke on the ephemeral CI device, not a handset."""
import os
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "com.shomer.phone.debug"
DUMP_PATH = "/data/local/tmp/shomer-e2e.xml"
assert os.environ.get("ANDROID_SERIAL") == "emulator-5554"


def adb(*args):
    return subprocess.check_output(("adb", *args), text=True, timeout=25).strip()


def shell(*args):
    return adb("shell", *args)


def start(*args):
    output = shell("am", "start", "-W", *args)
    assert "Status: ok" in output and "Error:" not in output, output


def key(name):
    shell("input", "keyevent", "KEYCODE_" + name)


def dump_screen():
    # Like "uiautomator dump", minus its wait for an idle screen (see tools/ci/ShomerDump.java).
    return subprocess.run(
        ("adb", "shell", "CLASSPATH=/data/local/tmp/shomerdump.jar:/system/framework/uiautomator.jar "
         "app_process /system/bin ShomerDump " + DUMP_PATH + " 240 320 2>&1"),
        text=True, timeout=25, stdout=subprocess.PIPE, stderr=subprocess.STDOUT).stdout.strip()


def snapshot():
    shell("rm", "-f", DUMP_PATH)
    output = dump_screen()
    if "dumped to" not in output:
        raise subprocess.SubprocessError(output)
    return [
        node.attrib for node in ET.fromstring(adb("exec-out", "cat", DUMP_PATH)).iter("node")
        if node.get("package") == PACKAGE
    ]


def resource(nodes, name):
    return [node for node in nodes if node.get("resource-id", "").endswith(":id/" + name)]


def wait_until(what, condition, seconds=30):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        try:
            nodes = snapshot()
        except (ET.ParseError, subprocess.SubprocessError):
            time.sleep(0.4)
            continue
        if condition(nodes):
            return nodes
        time.sleep(0.4)
    try:
        print(shell("dumpsys", "activity", "activities").count("\n"), "lines of activity state;",
              [line.strip() for line in shell("dumpsys", "activity", "activities").splitlines()
               if "mResumedActivity" in line or "topResumedActivity" in line][:2])
        shell("rm", "-f", DUMP_PATH)
        print(dump_screen())
        for node in ET.fromstring(adb("exec-out", "cat", DUMP_PATH)).iter("node"):
            print("screen:", node.get("package"), node.get("resource-id", "").rsplit("/", 1)[-1],
                  node.get("class", "").rsplit(".", 1)[-1], repr(node.get("text", "")[:60]))
    except Exception as error:
        print("screen not readable:", error)
    raise AssertionError(f"Timed out waiting for {what}")


def launcher():
    start("-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-p", PACKAGE)


def assert_installed():
    assert shell("pm", "path", PACKAGE).startswith("package:"), f"Missing APK: {PACKAGE}"


NUMBER = "2025550107"


def digits(text):
    return "".join(char for char in text if char.isascii() and char.isdigit())


def number_field(ui):
    return resource(ui, "dialpad_number")


def has_number(ui, expected):
    return any(digits(field.get("text", "")) == expected for field in number_field(ui))


def main():
    assert_installed()
    # ACTION_DIAL opens a preview only; never inject Call/OK or place a call.
    start("-a", "android.intent.action.DIAL", "-d", "tel:" + NUMBER, "-p", PACKAGE)
    wait_until("inert dial preview", lambda ui: has_number(ui, NUMBER))
    key("6")
    wait_until("appended keypad digit", lambda ui: has_number(ui, NUMBER + "6"))
    key("DEL")
    wait_until("deleted keypad digit", lambda ui: has_number(ui, NUMBER))
    print("PASS: installed Phone, opened a synthetic number preview and edited it with keypad keys")
    incoming_call_screens()
    green_key_only_on_home()


CALLER = "5550123"
CALL_ACTIVITY = PACKAGE + "/com.shomer.phone.activities.CallActivity"


def resumed_activity():
    for line in shell("dumpsys", "activity", "activities").splitlines():
        if "mResumedActivity" in line or "topResumedActivity" in line:
            return line.strip()
    return ""


def wait_for_call_screen(what, seconds=30):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if CALL_ACTIVITY in resumed_activity():
            return
        time.sleep(0.5)
    raise AssertionError(f"Timed out waiting for {what}; resumed: {resumed_activity()!r}")


def end_incoming():
    adb("emu", "gsm", "cancel", CALLER)
    deadline = time.monotonic() + 20
    while time.monotonic() < deadline and "mCallState=0" not in shell("dumpsys", "telephony.registry"):
        time.sleep(0.5)
    time.sleep(2)


def default_dialer():
    # Android 11's "cmd role" has no get-role-holders; Telecom's shell command reports the holder.
    try:
        return shell("telecom", "get-default-dialer")
    except subprocess.CalledProcessError:
        return ""


def wait_for_default_dialer(seconds=20):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if default_dialer() == PACKAGE:
            return
        time.sleep(0.5)
    roles = [line.strip() for line in shell("dumpsys", "role").splitlines() if "DIALER" in line or "holders" in line]
    raise AssertionError(f"{PACKAGE} is not the default dialer: {default_dialer()!r}; roles: {roles[:12]}")


def incoming_call_screens():
    """A synthetic incoming call on the emulator's simulated modem (no real network) must show the ringing
    screen, with the screen on and unlocked, and with the screen off (as when the flip is closed)."""
    shell("cmd", "role", "add-role-holder", "android.app.role.DIALER", PACKAGE)
    wait_for_default_dialer()
    key("HOME")
    adb("emu", "gsm", "call", CALLER)
    wait_for_call_screen("the ringing screen with the screen on")
    end_incoming()
    print("PASS: an incoming call opened the ringing screen (screen on)")
    key("HOME")
    key("SLEEP")
    time.sleep(2)
    adb("emu", "gsm", "call", CALLER)
    wait_for_call_screen("the ringing screen with the screen off")
    end_incoming()
    key("WAKEUP")
    shell("wm", "dismiss-keyguard")
    print("PASS: an incoming call opened the ringing screen (screen off)")


MAIN_ACTIVITY = PACKAGE + "/com.shomer.phone.activities.MainActivity"
CALL_BUTTON = PACKAGE + "/com.shomer.phone.activities.CallButtonActivity"


def home_package():
    out = shell("cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.HOME")
    return out.splitlines()[-1].split("/")[0].strip()


def phone_stays_closed(what, seconds=4):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        resumed = resumed_activity()
        assert PACKAGE + "/" not in resumed, f"{what} opened Phone: {resumed!r}"
        time.sleep(0.5)


def wait_for_resumed(what, component, seconds=20):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if component in resumed_activity():
            return
        time.sleep(0.5)
    raise AssertionError(f"Timed out waiting for {what}; resumed: {resumed_activity()!r}")


def back_home():
    key("WAKEUP")
    shell("wm", "dismiss-keyguard")
    key("HOME")
    home = home_package()
    wait_for_resumed("the home screen", home + "/")
    return home


def settle_home(seconds=30):
    """Home, and still home a few seconds later: a call screen that is just closing can bring Phone's
    previous screen back to the front after HOME."""
    deadline = time.monotonic() + seconds
    while True:
        home = back_home()
        time.sleep(3)
        if home + "/" in resumed_activity() and PACKAGE + "/" not in resumed_activity():
            return home
        if time.monotonic() > deadline:
            raise AssertionError(f"The home screen did not stay in front; resumed: {resumed_activity()!r}")


def green_key_only_on_home():
    """The green Call key (CALL_BUTTON) opens Recent calls only from the home screen; from any other app, or a
    sender that only claims to be the launcher, nothing opens."""
    # The emulator's own dialer also answers CALL_BUTTON, which would show a chooser instead.
    for stock in ("com.android.dialer",):
        try:
            shell("pm", "disable-user", "--user", "0", stock)
        except subprocess.CalledProcessError:
            pass
    home = settle_home()
    output = shell("am", "start", "-n", CALL_BUTTON)
    assert "Error:" not in output, output
    phone_stays_closed("CALL_BUTTON from the shell")
    output = shell("am", "start", "-n", CALL_BUTTON,
                   "--eu", "android.intent.extra.REFERRER", "android-app://com.shomer.launcher",
                   "--es", "android.intent.extra.REFERRER_NAME", "android-app://com.shomer.launcher")
    assert "Error:" not in output, output
    phone_stays_closed("CALL_BUTTON claiming to come from the launcher")
    print("PASS: CALL_BUTTON from a non-home sender opened nothing")

    start("-a", "android.settings.SETTINGS")
    wait_for_resumed("Settings", "com.android.settings/")
    key("CALL")
    phone_stays_closed("the green key in Settings")
    print("PASS: the green key in another app opened nothing")

    settle_home()
    key("CALL")
    wait_for_resumed(f"Recent calls from the green key on the home screen ({home})", MAIN_ACTIVITY)
    print("PASS: the green key on the home screen opened Recent calls")
    back_home()


if __name__ == "__main__":
    main()

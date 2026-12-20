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


def snapshot():
    shell("rm", "-f", DUMP_PATH)
    shell("uiautomator", "dump", DUMP_PATH)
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


if __name__ == "__main__":
    main()

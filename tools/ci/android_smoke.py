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


if __name__ == "__main__":
    main()

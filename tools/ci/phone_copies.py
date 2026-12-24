"""Phone-only same-task regression checks, on a fresh disposable Android 11 emulator."""
import itertools
import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET

from android_smoke import (PACKAGE, adb, shell, key, back_home, wait_for_resumed,
                           resumed_activity, wait_for_default_dialer, wait_until,
                           has_number, shows, number_field, snapshot, CALLER,
                           wait_for_call_screen, end_incoming, dump_screen, DUMP_PATH, default_dialer, resource)

MAIN = "MainActivity"
DIAL = "DialpadActivity"
SETTINGS = "SettingsActivity"
CALL = "CallActivity"
ROOT = "com.shomer.phone.activities."
LAUNCH = PACKAGE + "/" + ROOT + "SplashActivity.Green"
SCREENS = os.path.join(os.environ["RUNNER_TEMP"], "phone-copies")
os.makedirs(SCREENS, exist_ok=True)

# A launcher alias retains its own component in dumpsys, even though Android instantiates MainActivity.
# Only aliases whose manifest target is exactly MainActivity are normalized; a real Splash is not Main.
ANDROID = "{http://schemas.android.com/apk/res/android}"
MANIFEST = ET.parse(os.path.join(os.path.dirname(__file__), "../../app/src/main/AndroidManifest.xml"))
def full_class(name):
    return "com.shomer.phone" + name if name.startswith(".") else name
MAIN_ALIASES = {full_class(alias.get(ANDROID + "name")) for alias in MANIFEST.findall("./application/activity-alias")
                if full_class(alias.get(ANDROID + "targetActivity")) == ROOT + MAIN}

def screen_name(component):
    name = full_class(component.split("/", 1)[-1].rstrip("}"))
    return MAIN if name in MAIN_ALIASES else name.rsplit(".", 1)[-1]

def shot(name):
    with open(os.path.join(SCREENS, name + ".png"), "wb") as f:
        f.write(subprocess.check_output(("adb", "exec-out", "screencap", "-p"), timeout=30))

def evidence(name):
    # Gather the actual window (including the Android permission/role UI), not only Phone nodes.
    try:
        shot(name)
    except Exception as error:
        print(f"Screenshot capture failed: {error}", flush=True)
    try:
        shell("rm", "-f", DUMP_PATH)
        print(f"SCREEN {name}: {dump_screen()}", flush=True)
        raw = adb("exec-out", "cat", DUMP_PATH)
        with open(os.path.join(SCREENS, name + ".xml"), "w") as f:
            f.write(raw)
        import xml.etree.ElementTree as ET
        for n in ET.fromstring(raw).iter("node"):
            if n.get("text") or n.get("resource-id"):
                print("NODE:", n.get("package"), n.get("resource-id"), repr(n.get("text", "")[:120]), flush=True)
    except Exception as error:
        print(f"UI capture failed: {error}", flush=True)
    print("Resumed:", resumed_activity(), "default dialer:", default_dialer(), "Phone tasks:", tasks(), flush=True)


def tasks():
    found = {}
    for line in shell("dumpsys", "activity", "activities").splitlines():
        m = re.search(r"^\s*\* Hist\s+#\d+: ActivityRecord\{\S+ \S+ (\S+/\S+) t(\d+)( f\})?", line)
        if m and m.group(1).startswith(PACKAGE + "/") and not m.group(3):
            name = screen_name(m.group(1))
            found.setdefault(m.group(2), []).insert(0, name)
    return found

def top():
    line = resumed_activity()
    if PACKAGE + "/" not in line:
        return ""
    return screen_name(line.split(PACKAGE + "/", 1)[1].split()[0])

def wait_top(expected, seconds=20):
    until = time.monotonic() + seconds
    while time.monotonic() < until:
        current = top()
        if current in expected:
            if current != MAIN:
                return current
            # The alias is an identity hint, not permission to accept an actual splash, setup, or stale window.
            try:
                ui = snapshot()
                if resource(ui, "main_coordinator") and resource(ui, "main_title") and resource(ui, "main_softkeys"):
                    return MAIN
            except (ET.ParseError, subprocess.SubprocessError):
                pass
        time.sleep(.25)
    evidence("wait-surface-failed")
    raise AssertionError(f"Expected {expected}, found {resumed_activity()}")

def start(*args, root=False):
    command = ("su", "0", "am", "start", "-W") if root else ("am", "start", "-W")
    output = shell(*command, *args)
    print("START:", " ".join(args), output, flush=True)
    assert "Status: ok" in output and "Error:" not in output and "Exception" not in output, output

def distinct():
    records = tasks()
    assert records, "No Phone task visible"
    duplicates = [(task, name, screens) for task, screens in records.items()
                  for name in (MAIN, DIAL, SETTINGS) if screens.count(name) > 1]
    assert not duplicates, f"Duplicate screens: {duplicates}"
    return records

def enter(way):
    if way == "+KEYCODE_5":
        key("5")
        wait_top({DIAL})
        return
    previous = top()
    back_home()
    if way in ("icon", "open"):
        flags = "0x10200000" if way == "icon" else "0x10000000"
        start("-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-f", flags, "-n", LAUNCH)
        # Android may resume the previous foreground screen instead of invoking Splash.
        wait_top({MAIN, previous} - {""})
    elif way == "call-key":
        key("CALL")  # from the actual current home app, not an adb-shell spoof
        wait_top({MAIN})
    elif way == "missed-card":
        start("-a", "com.shomer.phone.action.MISSED_CALL_OPEN", "-n",
              PACKAGE + "/" + ROOT + "MissedCallActionActivity", root=True)
        wait_top({MAIN})
    elif way == "call-log":
        start("-a", "android.intent.action.VIEW", "-t", "vnd.android.cursor.dir/calls", "-p", PACKAGE)
        wait_top({MAIN})
    elif way == "hold-3-at-home":
        start("-a", "com.shomer.phone.action.SPEED_DIAL", "--ei", "com.shomer.phone.extra.DIGIT", "3",
              "-p", PACKAGE, root=True)
        wait_top({DIAL})
    elif way == "settings":
        start("-a", "android.intent.action.APPLICATION_PREFERENCES", "-p", PACKAGE)
        wait_top({SETTINGS})
    else:
        if way == "tel-link":
            start("-a", "android.intent.action.VIEW", "-c", "android.intent.category.BROWSABLE",
                  "-d", "tel:5551234", "-p", PACKAGE)
        else:
            data = () if way == "dial-app" else ("-d", "tel:" + way[-1])
            start("-a", "android.intent.action.DIAL", *data, "-p", PACKAGE)
        wait_top({DIAL})

WAYS = ["icon", "open", "dial-app", "dial-5", "dial-7", "tel-link", "call-key", "missed-card", "call-log",
        "hold-3-at-home", "settings"]
MIXES = ["icon +KEYCODE_5 icon", "icon +KEYCODE_5 open", "icon +KEYCODE_5 dial-7", "icon +KEYCODE_5 call-key",
         "icon +KEYCODE_5 missed-card", "dial-5 dial-7 dial-app tel-link", "dial-app icon dial-app icon",
         "icon open missed-card call-key icon", "missed-card open dial-5 icon"]
ORDERS = [[x] for x in WAYS] + [list(x) for x in itertools.product(WAYS, repeat=2)]
ORDERS += [x.split() for x in MIXES] + [list(x) for x in itertools.permutations(["icon", "open", "dial-app"])]
assert len(ORDERS) == 147

def reset():
    back_home()
    shell("am", "force-stop", PACKAGE)

def verify_orders():
    failures = []
    for i, order in enumerate(ORDERS, 1):
        try:
            reset()
            for way in order:
                enter(way)
                time.sleep(.4)
                distinct()
            if len(order) != 2:
                shot(f"order-{i:03d}")
            print(f"PASS {i}/147: {' > '.join(order)}: {tasks()}", flush=True)
        except Exception as error:
            shot(f"failed-order-{i:03d}")
            failures.append((order, str(error)))
            print(f"FAIL {i}/147: {order}: {error}; {tasks()}", flush=True)
    assert not failures, f"{len(failures)} failed orders: {failures}"

def draft_checks():
    reset()
    enter("icon")
    key("5")
    wait_until("initial keypad digit", lambda ui: has_number(ui, "5"))
    key("6")
    wait_until("edited draft", lambda ui: has_number(ui, "56"))
    enter("settings")
    enter("dial-app")
    wait_until("draft after Settings and blank keypad entry", lambda ui: has_number(ui, "56"))
    distinct()
    enter("dial-7")
    wait_until("replacement confirmation", lambda ui: shows(ui, "Replace the unfinished number?"))
    key("BACK")
    wait_until("cancel keeps existing draft", lambda ui: has_number(ui, "56"))
    shot("draft-retained")
    enter("dial-7")
    wait_until("replacement confirmation again", lambda ui: shows(ui, "Replace the unfinished number?"))
    # Direction keys navigate the dialog and OK activates only the focused Replace button.
    from android_smoke import highlighted
    for _ in range(6):
        if highlighted(snapshot(), "Replace") or highlighted(snapshot(), "REPLACE"):
            break
        key("TAB")
    else:
        raise AssertionError("Replace never received keypad focus")
    key("DPAD_CENTER")
    wait_until("explicitly accepted new number", lambda ui: has_number(ui, "7"))
    shot("replacement-accepted")
    key("8")
    wait_until("new locally edited draft", lambda ui: has_number(ui, "78"))
    adb("emu", "gsm", "call", CALLER)
    wait_for_call_screen("incoming call over unfinished keypad")
    shot("incoming-over-draft")
    end_incoming()
    enter("dial-app")
    wait_until("draft after interrupted call", lambda ui: has_number(ui, "78"))
    distinct()
    shot("call-ended-draft")
    # Do not equate force-stop with process death. Android may restore a task's saved record or create a new one.
    before = tasks()
    back_home()
    shell("am", "kill", PACKAGE)
    enter("dial-app")
    current = tasks()
    ui = wait_until("passive keypad after background process kill", lambda ui: bool(number_field(ui)))
    if has_number(ui, "78"):
        print("PASS: Android restored the keypad draft after background kill")
    else:
        print(f"NOTE: Android reopened a fresh keypad after background kill; before={before}, after={current}. "
              "No process-death persistence beyond restored activity state is promised.")
    distinct()

def external_back():
    reset()
    fixture = PACKAGE + "/com.shomer.phone.testing.DialCallerActivity"
    start("-n", fixture)
    wait_until("external task dial preview", lambda ui: has_number(ui, "77"))
    records = tasks()
    assert any("DialCallerActivity" in stack and DIAL in stack for stack in records.values()), records
    for _ in range(3):
        key("BACK")
        time.sleep(.4)
    wait_for_resumed("external task caller after Back", fixture)
    shot("external-caller-back")

def main():
    shell("cmd", "role", "add-role-holder", "android.app.role.DIALER", PACKAGE)
    wait_for_default_dialer()
    # The emulator's own dialer otherwise also answers the green key.
    try:
        shell("pm", "disable-user", "--user", "0", "com.android.dialer")
    except subprocess.CalledProcessError:
        pass
    # First launcher entry on the fresh installation, before any explicit ACTION_DIAL initialization.
    # Splash is never accepted as success, and the setup state is recorded separately.
    try:
        back_home()
        start("-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER",
              "-f", "0x10200000", "-n", LAUNCH)
        wait_top({MAIN})
        evidence("initial-launcher-main")
        distinct()
        print("PASS: genuinely fresh launcher entry reached Main", flush=True)
        # The next test force-stops Phone and independently reopens its launcher.
        draft_checks()
        external_back()
        verify_orders()
    except Exception:
        evidence("preflight-or-suite-failed")
        raise

if __name__ == "__main__":
    main()

"""Phone-only single-screen and external-caller regression checks on Android 11."""
import itertools
import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET

from android_smoke import (PACKAGE, adb, shell, key, back_home, wait_for_resumed,
                           resumed_activity, wait_for_default_dialer, wait_until,
                           has_number, shows, number_field, snapshot, CALLER, home_package,
                           wait_for_call_screen, end_incoming, dump_screen, DUMP_PATH, default_dialer, resource, bounds)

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
    across = {name: sum(stack.count(name) for stack in records.values()) for name in (MAIN, DIAL, SETTINGS)}
    assert all(count <= 1 for count in across.values()), f"Duplicate Phone screens across tasks: {across}, {records}"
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

def blank_entry(what):
    ui = wait_until(what, lambda ui: any(
        field.get("text", "").replace("|", "").strip() == "" for field in number_field(ui)))
    assert not shows(ui, "Replace the unfinished number?"), what
    distinct()


def assert_number(what, expected):
    ui = wait_until(what, lambda ui: has_number(ui, expected))
    assert not shows(ui, "Replace the unfinished number?"), what
    distinct()


def local_activity_id():
    # The Activity object (rather than its task record) changes on configuration recreation.
    top_dump = shell("dumpsys", "activity", "top")
    matches = []
    for block in re.split(r"(?m)^\s*ACTIVITY ", top_dump)[1:]:
        header = block.splitlines()[0]
        if PACKAGE + "/" in header and "DialpadActivity" in header:
            instance = re.search(r"Local Activity (\S+) State:", block)
            if instance:
                matches.append(instance.group(1))
    assert len(matches) == 1, f"Expected one local Dialpad Activity instance, found {matches}"
    return matches[0]


def configuration_keeps_current_number():
    prior = shell("settings", "get", "system", "font_scale").strip()
    previous = local_activity_id()
    target = "1.15" if prior != "1.15" else "1.0"
    try:
        shell("settings", "put", "system", "font_scale", target)
        deadline = time.monotonic() + 25
        while time.monotonic() < deadline:
            if top() == DIAL:
                try:
                    if local_activity_id() != previous:
                        break
                except AssertionError:
                    pass
            time.sleep(.35)
        else:
            raise AssertionError("Font scaling did not recreate the foreground Dialpad Activity")
        assert_number("same-screen configuration recreation retained current number", "78")
        shot("configuration-kept-current-number")
    finally:
        if prior == "null":
            shell("settings", "delete", "system", "font_scale")
        else:
            shell("settings", "put", "system", "font_scale", prior)
        wait_top({DIAL})
        assert_number("number after restoring emulator font scale", "78")


def fresh_entry_checks():
    reset()
    enter("icon")
    key("5")
    assert_number("initial keypad digit", "5")
    key("6")
    assert_number("uninterrupted editing", "56")
    # A genuine stop (not merely a new DIAL intent) discards the typed half-number.
    start("-a", "android.intent.action.APPLICATION_PREFERENCES", "-p", PACKAGE)
    wait_top({SETTINGS})
    records = distinct()
    assert any(DIAL in names and SETTINGS in names for names in records.values()), records
    key("BACK")
    wait_top({DIAL})
    blank_entry("return to the same keypad from Settings is empty, without a new DIAL intent")
    key("5")
    key("6")
    assert_number("another unfinished number", "56")
    enter("settings")
    enter("dial-app")
    blank_entry("blank entry after Settings must discard unfinished digits")
    shot("blank-after-settings")

    key("5")
    key("6")
    assert_number("new partial number", "56")
    # Do not go Home first: replacement must also work while the old keypad is live.
    start("-a", "android.intent.action.DIAL", "-d", "tel:7", "-p", PACKAGE)
    wait_top({DIAL})
    assert_number("new explicit number replaces old text immediately", "7")
    shot("new-number-no-prompt")
    key("8")
    assert_number("new number remains editable", "78")
    configuration_keeps_current_number()

    adb("emu", "gsm", "call", CALLER)
    wait_for_call_screen("incoming call over unfinished keypad")
    shot("incoming-over-draft")
    assert top() == CALL
    end_incoming()
    enter("dial-app")
    blank_entry("new blank entry after call interruption has no old number")
    shot("call-ended-empty")

    key("5")
    key("6")
    assert_number("new digits before leaving", "56")
    enter("call-key")
    key("7")
    wait_top({DIAL})
    assert_number("fresh digit from Main starts its own number", "7")
    shot("fresh-digit")
    enter("call-key")
    ui = wait_until("Main dialpad button", lambda ui: bool(resource(ui, "main_dialpad")))
    box = bounds(resource(ui, "main_dialpad")[0])
    assert box
    shell("input", "tap", str((box[0] + box[2]) // 2), str((box[1] + box[3]) // 2))
    wait_top({DIAL})
    blank_entry("internal blank keypad entry from Main starts empty")

    key("7")
    key("8")
    assert_number("new unfinished number before background kill", "78")
    # Actual background process death, not force-stop. The original task record remains visible.
    before = tasks()
    assert sum(names.count(DIAL) for names in before.values()) == 1, before
    kill_background()
    enter("dial-app")
    blank_entry("implicit DIAL after real process death must not resurrect old digits")
    after = distinct()
    assert any(task in before and DIAL in names for task, names in after.items()), (before, after)
    shot("implicit-process-death-empty")
    print(f"PASS: implicit DIAL reused the original task with empty keypad after process death: {after}", flush=True)
    start("-a", "android.intent.action.DIAL", "-d", "tel:9", "-p", PACKAGE)
    wait_top({DIAL})
    assert_number("new prefill after background process death", "9")


def kill_background():
    def pid():
        return subprocess.run(("adb", "shell", "pidof", PACKAGE), text=True, timeout=25,
                              stdout=subprocess.PIPE).stdout.strip()
    before = pid()
    assert before, "Phone must have a live process before simulating background death"
    back_home()
    # Wait for the normal stop/state-save transition before a background kill; no task is cleared.
    time.sleep(1)
    shell("am", "kill", PACKAGE)
    until = time.monotonic() + 10
    while pid() and time.monotonic() < until:
        time.sleep(.25)
    assert not pid(), f"Background kill did not actually remove Phone process {before}"
    print("PASS: background process was killed, not force-stopped", flush=True)

def external_role_routes():
    # All role-eligibility routes must resolve to the new transient implicit entry.
    for args in (("-a", "android.intent.action.DIAL"),
                 ("-a", "android.intent.action.DIAL", "-d", "tel:77"),
                 ("-a", "android.intent.action.VIEW", "-c", "android.intent.category.BROWSABLE", "-d", "tel:77")):
        result = shell("cmd", "package", "resolve-activity", "--brief", *args, "-p", PACKAGE)
        assert "DialEntryActivity" in result, (args, result)
    # Legacy direct callers still get a passive preview; they own their task flags.
    reset()
    start("-a", "android.intent.action.DIAL", "-d", "tel:77", "-n", PACKAGE + "/" + ROOT + DIAL)
    wait_until("legacy explicit dial preview", lambda ui: has_number(ui, "77"))
    key("8")
    wait_until("legacy edited number", lambda ui: has_number(ui, "778"))
    kill_background()
    # An explicit caller can request non-clearing reorder itself. We claim this behavior only
    # for that opt-in flag, not arbitrary old explicit starts with no task flags.
    start("-a", "android.intent.action.DIAL", "-f", "0x20000", "-n", PACKAGE + "/" + ROOT + DIAL)
    blank_entry("legacy explicit reorder after actual process death has no old digits")
    shot("explicit-opt-in-process-death")
    start("-a", "android.intent.action.DIAL", "-d", "tel:99", "-f", "0x20000", "-n", PACKAGE + "/" + ROOT + DIAL)
    assert_number("legacy explicit new number replaces empty restored keypad", "99")
    print("PASS: legacy explicit DIAL, caller-requested REORDER_TO_FRONT, reused task without old digits", flush=True)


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

def cross_task_duplicate_entry():
    """Two real external caller tasks, followed by an explicit Main open.
    The retired activity is Phone's own and both caller roots must survive."""
    reset()
    fixture = PACKAGE + "/com.shomer.phone.testing.DialCallerActivity"
    start("-f", "0x18000000", "-n", fixture)
    wait_until("first caller dial preview", lambda ui: has_number(ui, "77"))
    first = distinct()
    assert any("DialCallerActivity" in stack for stack in first.values()), first
    start("-f", "0x18000000", "-n", fixture)
    wait_until("second caller dial preview", lambda ui: has_number(ui, "77"))
    deadline = time.monotonic() + 15
    while time.monotonic() < deadline:
        current = tasks()
        if sum(stack.count(DIAL) for stack in current.values()) == 1 and sum(
                stack.count("DialCallerActivity") for stack in current.values()) >= 2:
            break
        time.sleep(.25)
    else:
        raise AssertionError(f"Phone did not retire old ordinary keypad without removing caller roots: {tasks()}")
    distinct()
    for _ in range(3):
        key("BACK")
        time.sleep(.3)
    wait_for_resumed("second caller after ordinary keypad Back", fixture)
    # Main's singleTask launch must not produce another Phone root or erase a caller.
    start("-f", "0x18000000", "-n", PACKAGE + "/" + ROOT + MAIN)
    wait_top({MAIN})
    start("-f", "0x18000000", "-n", PACKAGE + "/" + ROOT + MAIN)
    wait_top({MAIN})
    final = distinct()
    assert sum(stack.count(MAIN) for stack in final.values()) == 1, final
    assert sum(stack.count("DialCallerActivity") for stack in final.values()) >= 2, final
    print("PASS: external callers keep their own tasks; only one ordinary Phone screen per class survives", flush=True)


def standalone_dial_task_identity():
    """Exact regression: the first standalone ACTION_DIAL created the task,
    its normal launcher entry showed Main, and Android then mistook the next
    DIAL for simply moving that task with Main to the foreground.

    Keep the original exhaustive order below too; this preflight fails early
    and requires both the actual Main surface and passive, empty keypad.
    """
    reset()
    enter("dial-app")
    blank_entry("new standalone blank keypad")
    enter("icon")
    wait_top({MAIN})
    distinct()
    enter("dial-app")
    blank_entry("second standalone DIAL after the real Main surface")
    enter("icon")
    wait_top({MAIN})
    distinct()
    print("PASS: standalone task ownership DIAL > icon > DIAL > icon", flush=True)


def abandoned_submenus_and_call_tasks():
    # Keep ordinary caller history, but a fresh keypad entry must not reorder
    # an old Settings/diagnostic screen under it.
    reset()
    enter("icon")
    key("5")
    assert_number("new keypad for stack test", "5")
    start("-a", "android.intent.action.APPLICATION_PREFERENCES", "-p", PACKAGE)
    wait_top({SETTINGS})
    # Open the same Settings sub-screen again through the actual private component.
    start("-n", PACKAGE + "/" + ROOT + "VoicemailDiagnosticsActivity", root=True)
    wait_top({"VoicemailDiagnosticsActivity"})
    start("-a", "android.intent.action.DIAL", "-d", "tel:7", "-f", "0x10000000", "-p", PACKAGE)
    wait_top({DIAL})
    assert_number("fresh standalone DIAL above Settings", "7")
    records = distinct()
    own = next(names for names in records.values() if DIAL in names)
    assert SETTINGS not in own and "VoicemailDiagnosticsActivity" not in own, records
    # Actual incoming emulator call over the fresh keypad must return to the
    # same ordinary keypad, without another in-call activity on the back stack.
    for _ in range(2):
        adb("emu", "gsm", "call", CALLER)
        wait_for_call_screen("incoming call stack isolation")
        end_incoming()
        wait_top({DIAL})
        wait_until("no obsolete call task", lambda _: all(CALL not in names for names in tasks().values()))
    key("BACK")
    wait_for_resumed("standalone keypad returns to Home, not abandoned Phone", home_package() + "/")
    assert all(not any(x in names for x in (MAIN, DIAL, SETTINGS, CALL, "VoicemailDiagnosticsActivity"))
               for names in tasks().values()), tasks()
    shot("fresh-entry-no-abandoned-submenus-after-calls")
    print("PASS: repeated calls leave one ordinary root; fresh DIAL retires abandoned Settings and diagnostics", flush=True)



def home_digit_after_end():
    """Exact launcher source 0.1.17: ACTION_DIAL tel:digit + package + NEW_TASK.
    End is a task background transition, not force-stop or process kill."""
    setting = shell("settings", "get", "system", "end_button_behavior").strip()
    try:
        # Android's emulator may map End to Sleep instead of Home. Use the phone-like
        # policy configuration; if the AOSP target does not support it, use identical
        # HOME background transition and assert the actual Home surface before DIAL.
        shell("settings", "put", "system", "end_button_behavior", "1")
        for nested in (False, True):
            reset()
            enter("icon")
            # Deliberate Recents -> keypad -> empty Back still returns to Recents.
            key("5")
            assert_number("internal Recents keypad", "5")
            key("BACK")
            blank_entry("internal cleared keypad")
            key("BACK")
            wait_top({MAIN})
            if nested:
                start("-a", "android.intent.action.APPLICATION_PREFERENCES", "-p", PACKAGE)
                wait_top({SETTINGS})
                start("-n", PACKAGE + "/" + ROOT + "VoicemailDiagnosticsActivity", root=True)
                wait_top({"VoicemailDiagnosticsActivity"})
            pid = shell("pidof", PACKAGE).strip()
            assert pid
            key("ENDCALL")
            try:
                wait_for_resumed("End exits Phone to Home", home_package() + "/", seconds=4)
            except AssertionError:
                print("Emulator End policy differs from TCL; exercising the same actual Home transition", flush=True)
                back_home()
            # This is the exact flags/action/data of the real Shomer Home digit entry.
            start("-a", "android.intent.action.DIAL", "-d", "tel:6", "-f", "0x10000000", "-p", PACKAGE)
            assert_number("new Home digit keypad", "6")
            key("BACK")
            blank_entry("Home digit cleared")
            key("BACK")
            wait_for_resumed("empty Back returns to Home", home_package() + "/")
            assert all(not any(x in names for x in (MAIN, DIAL, SETTINGS, "VoicemailDiagnosticsActivity"))
                       for names in tasks().values()), tasks()
            assert shell("pidof", PACKAGE).strip() == pid, "Navigation must preserve warm Phone process"
            shot("home-digit-after-end-" + ("nested" if nested else "recents"))
            enter("icon")
            wait_top({MAIN})
        # A dead stopped Main record is not allowed to reappear beneath a fresh keypad.
        reset()
        enter("icon")
        kill_background()
        start("-a", "android.intent.action.DIAL", "-d", "tel:6", "-f", "0x10000000", "-p", PACKAGE)
        assert_number("standalone digit with process-dead Main", "6")
        key("BACK")
        blank_entry("clear process-dead Main case")
        key("BACK")
        wait_for_resumed("Back after process death returns Home", home_package() + "/")
        enter("icon")
        wait_top({MAIN})
        print("PASS: Recents/nested > End/Home > standalone digit > clear > Back returns Home; internal Back and warm process preserved", flush=True)
    finally:
        if setting == "null":
            shell("settings", "delete", "system", "end_button_behavior")
        else:
            shell("settings", "put", "system", "end_button_behavior", setting)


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
        standalone_dial_task_identity()
        fresh_entry_checks()
        external_role_routes()
        external_back()
        cross_task_duplicate_entry()
        abandoned_submenus_and_call_tasks()
        home_digit_after_end()
        verify_orders()
    except Exception:
        evidence("preflight-or-suite-failed")
        raise

if __name__ == "__main__":
    main()

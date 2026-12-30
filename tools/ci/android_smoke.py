"""Black-box Android 11 smoke on the ephemeral CI device, not a handset."""
import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = os.environ.get("SHOMER_PACKAGE", "com.shomer.phone.debug")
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
    nodes = [node.attrib for node in ET.fromstring(adb("exec-out", "cat", DUMP_PATH)).iter("node")]
    close_emulator_home_crash(nodes)
    return [node for node in nodes if node.get("package") == PACKAGE]


def close_emulator_home_crash(nodes):
    """The AOSP image's own home app (Quickstep) sometimes stops while the emulator starts, and its dialog then
    covers Phone. Close that one dialog only: a crash dialog about any other app, Phone included, stays and fails."""
    titles = [node.get("text", "") for node in resource(nodes, "alertTitle") if node.get("package") == "android"]
    if titles not in (["Quickstep keeps stopping"], ["Quickstep has stopped"], ["Quickstep isn't responding"]):
        return
    for button in resource(nodes, "aerr_close"):
        left, top, right, bottom = bounds(button)
        print(f"NOTE: closed the emulator's dialog {titles[0]!r}", flush=True)
        shell("input", "tap", str((left + right) // 2), str((top + bottom) // 2))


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
    # By component, as a home app opens it: the icon's intent filter has no DEFAULT category, so an
    # intent that names only the package never resolves.
    start("-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER",
          "-n", PACKAGE + "/com.shomer.phone.activities.SplashActivity.Green")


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
    accountless_contacts_show_everywhere()
    older_calls_get_names_after_an_import()
    large_contact_index_rapid_edits_and_revocation()
    exact_number_history_large_log()


CALLER = "5550123"
CALL_ACTIVITY = PACKAGE + "/com.shomer.phone.activities.CallActivity"


def resumed_activity():
    for line in shell("dumpsys", "activity", "activities").splitlines():
        if "mResumedActivity" in line or "topResumedActivity" in line:
            # Android shortens "com.shomer.phone/com.shomer.phone.X" to "com.shomer.phone/.X"
            return line.strip().replace("com.shomer.phone/.", "com.shomer.phone/com.shomer.phone.")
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


def handoff_event_marker():
    """Retain the exact last lifecycle event; no log clearing or pixel claim."""
    result = adb("logcat", "-b", "events", "-d", "-v", "epoch", "-s",
                 "wm_on_resume_called:I", "wm_resume_activity:I",
                 "am_on_resume_called:I", "am_resume_activity:I", "*:S")
    lines = [line for line in result.splitlines() if "resume" in line]
    assert lines, "Android activity-resume events unavailable"
    return lines[-1]


def assert_no_home_resume(marker, target, what):
    """Fail if Home really resumed between the visible source and target."""
    result = adb("logcat", "-b", "events", "-d", "-v", "epoch", "-s",
                 "wm_on_resume_called:I", "wm_resume_activity:I",
                 "am_on_resume_called:I", "am_resume_activity:I", "*:S")
    lines = result.splitlines()
    assert marker in lines, "Activity event boundary lost before checking " + what
    current = lines[lines.index(marker) + 1:]
    home = home_package()
    assert any(target in line for line in current), (what, "destination resume not recorded", current)
    assert not any(home + "/" in line or home + "." in line for line in current), (
        what, "Home resumed during handoff", current)
    print("PASS: no Android Home activity resume during " + what, flush=True)


def phone_stays_closed(what, original, seconds=4):
    # CallButtonActivity is an exported, translucent, no-history *dispatcher* with no UI.
    # am start may return before its onCreate/finish completes. Only this exact component
    # can briefly be resumed; no other Phone activity may ever appear.
    started = time.monotonic()
    deadline = started + seconds
    stable_since = None
    while time.monotonic() < deadline:
        resumed = resumed_activity()
        now = time.monotonic()
        if re.search(r"\s" + re.escape(CALL_BUTTON) + r"\s", resumed):
            assert now - started < 1.5, f"{what} left the CallButton dispatcher in front: {resumed!r}"
            stable_since = None
        else:
            assert PACKAGE + "/" not in resumed, f"{what} opened Phone: {resumed!r}"
            if original in resumed:
                if stable_since is None:
                    stable_since = now
            else:
                assert now - started < 1.5, f"{what} did not return to the original screen: {resumed!r}"
                stable_since = None
        time.sleep(0.25)
    assert stable_since is not None and time.monotonic() - stable_since >= 2, (
        f"{what} did not leave the original screen stable for two seconds")
    records = shell("dumpsys", "activity", "activities")
    assert not any("Hist #" in line and CALL_BUTTON in line for line in records.splitlines()), (
        f"{what} left a CallButton activity record behind")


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
    phone_stays_closed("CALL_BUTTON from the shell", home + "/")
    output = shell("am", "start", "-n", CALL_BUTTON,
                   "--eu", "android.intent.extra.REFERRER", "android-app://com.shomer.launcher",
                   "--es", "android.intent.extra.REFERRER_NAME", "android-app://com.shomer.launcher")
    assert "Error:" not in output, output
    phone_stays_closed("CALL_BUTTON claiming to come from the launcher", home + "/")
    print("PASS: CALL_BUTTON from a non-home sender opened nothing")

    start("-a", "android.settings.SETTINGS")
    wait_for_resumed("Settings", "com.android.settings/")
    key("CALL")
    phone_stays_closed("the green key in Settings", "com.android.settings/")
    print("PASS: the green key in another app opened nothing")

    settle_home()
    key("CALL")
    wait_for_resumed(f"Recent calls from the green key on the home screen ({home})", MAIN_ACTIVITY)
    print("PASS: the green key on the home screen opened Recent calls")
    back_home()


# The TCL Flip 2's MediaTek contacts provider keeps a settings row for its own local account and stores
# account-less raw contacts (every vCard import) under it. Fossify Commons then drops the account-less
# source, which hid every imported contact here. Recreate that row, then store contacts the way an import does.
MTK_LOCAL = ("Phone", "Local Phone Account")
CONTACTS = "content://com.android.contacts/"
CALLER_NAME = "Caller Imported"
FAVORITE_NAME, FAVORITE_NUMBER, FAVORITE_KEYS = "Wyze Imported", "2025551001", "9993"


def content(*args):
    return shell("content", *args)


def rows(output):
    return [line for line in output.splitlines() if line.startswith("Row: ")]


def quoted(text):
    assert '"' not in text
    return '"' + text + '"'


def add_mediatek_local_account_row():
    name, kind = MTK_LOCAL
    where = quoted(f"account_name='{name}' AND account_type='{kind}'")
    if not rows(content("query", "--uri", CONTACTS + "settings", "--where", where)):
        content("insert", "--uri", CONTACTS + "settings",
                "--bind", "account_name:s:" + name, "--bind", "account_type:s:" + quoted(kind),
                "--bind", "ungrouped_visible:i:1", "--bind", "should_sync:i:1")
    assert rows(content("query", "--uri", CONTACTS + "settings", "--where", where)), "No MediaTek local account row"


def add_accountless_contact(name, number):
    content("insert", "--uri", CONTACTS + "raw_contacts", "--bind", "aggregation_mode:i:0")
    newest = max(int(re.search(r"_id=(\d+)", row).group(1)) for row in rows(
        content("query", "--uri", CONTACTS + "raw_contacts", "--projection", "_id")))
    for mimetype, value in (("name", name), ("phone_v2", number)):
        kind = ("--bind", "data2:i:2") if mimetype == "phone_v2" else ()
        content("insert", "--uri", CONTACTS + "data", "--bind", f"raw_contact_id:i:{newest}",
                "--bind", "mimetype:s:vnd.android.cursor.item/" + mimetype,
                "--bind", "data1:s:" + quoted(value), *kind)
    stored = rows(content("query", "--uri", CONTACTS + "raw_contacts", "--projection",
                          "display_name:account_name:account_type", "--where", quoted(f"_id={newest}")))
    assert len(stored) == 1 and f"display_name={name}" in stored[0] and "account_name=NULL" in stored[0] \
        and "account_type=NULL" in stored[0], stored


def shows(nodes, text):
    return any(text in node.get("text", "") for node in nodes)


def bounds(node):
    match = re.fullmatch(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", node.get("bounds", ""))
    return tuple(map(int, match.groups())) if match else None


def highlighted(nodes, text):
    """The row holding this text has the D-pad highlight (not the whole list, which may also hold focus)."""
    for label in (node for node in nodes if node.get("text", "") == text and bounds(node)):
        left, top, right, bottom = bounds(label)
        x, y = (left + right) // 2, (top + bottom) // 2
        for node in nodes:
            if (node.get("focused") == "true" or node.get("selected") == "true") and bounds(node):
                l, t, r, b = bounds(node)
                if l <= x <= r and t <= y <= b and b - t <= 3 * (bottom - top):
                    return True
    return False


def choose(text, steps=12):
    """Move the highlight down to this row with the D-pad, then press OK."""
    for _ in range(steps):
        try:
            if highlighted(snapshot(), text):
                key("DPAD_CENTER")
                return
        except (ET.ParseError, subprocess.SubprocessError):
            continue
        key("DPAD_DOWN")
        time.sleep(0.4)
    wait_until(f"the D-pad highlight on {text!r}", lambda ui: highlighted(ui, text), seconds=2)
    key("DPAD_CENTER")


def open_page(menu_item, fragment, expected):
    shell("am", "force-stop", PACKAGE)
    launcher()
    wait_until("the call history", lambda ui: resource(ui, "recents_list"))
    key("MENU")
    wait_until(f"{menu_item} in the menu", lambda ui: shows(ui, menu_item))
    choose(menu_item)
    ui = wait_until(f"{expected} in {menu_item}",
                    lambda ui: resource(ui, fragment) and not resource(ui, "recents_list") and shows(ui, expected))
    print(f"PASS: {menu_item} shows the account-less contact {expected!r}", flush=True)
    return ui


def accountless_contacts_show_everywhere():
    """Contacts stored like a vCard import, with the MediaTek settings row present, must show in every list."""
    add_mediatek_local_account_row()
    add_accountless_contact(CALLER_NAME, CALLER)
    add_accountless_contact(FAVORITE_NAME, FAVORITE_NUMBER)
    content("update", "--uri", CONTACTS + "contacts", "--bind", "starred:i:1",
            "--where", quoted(f"display_name='{FAVORITE_NAME}'"))
    starred = rows(content("query", "--uri", CONTACTS + "contacts", "--projection", "display_name",
                           "--where", "starred=1"))
    assert len(starred) == 1 and FAVORITE_NAME in starred[0], starred

    # The synthetic incoming calls above are in the call history; their number now has a name.
    shell("am", "force-stop", PACKAGE)
    launcher()
    wait_until("the caller's name in Recent calls", lambda ui: any(
        CALLER_NAME in node.get("text", "") for node in resource(ui, "item_recents_name")))
    print("PASS: Recent calls names the account-less caller", flush=True)

    ui = open_page("Contacts", "contacts_fragment", FAVORITE_NAME)
    assert shows(ui, CALLER_NAME), "Contacts lacks " + CALLER_NAME
    ui = open_page("Favorites", "favorites_fragment", FAVORITE_NAME)
    assert not shows(ui, CALLER_NAME), "Favorites shows a contact that is not a favorite"

    # Dialpad search by name: 9993 spells Wyze and is not part of either number.
    start("-a", "android.intent.action.DIAL", "-p", PACKAGE)
    wait_until("the empty dialpad", number_field)
    for digit in FAVORITE_KEYS:
        key(digit)
    wait_until("the contact found by its letters in the dialpad", lambda ui: has_number(ui, FAVORITE_KEYS)
               and resource(ui, "dialpad_list") and shows(ui, FAVORITE_NAME))
    print("PASS: dialpad search finds the account-less contact by name", flush=True)

    # Speed dial: pick the contact for an empty slot. The screen is not exported, so open it as root (AOSP image).
    shell("am", "force-stop", PACKAGE)
    output = shell("su", "0", "am", "start", "-W", "-n", PACKAGE + "/com.shomer.phone.activities.ManageSpeedDialActivity",
                   "--ei", "com.shomer.phone.extra.SPEED_DIAL_SLOT", "5")
    assert "Status: ok" in output and "Error:" not in output, output
    wait_until("the speed dial source choice", lambda ui: shows(ui, "Choose a contact"))
    choose("Choose a contact")
    wait_until("the contacts to pick for speed dial", lambda ui: resource(ui, "select_contact_list")
               and shows(ui, FAVORITE_NAME) and shows(ui, CALLER_NAME))
    choose(FAVORITE_NAME)
    wait_until("the contact saved on speed dial 5", lambda ui: not resource(ui, "select_contact_list") and any(
        FAVORITE_NAME in node.get("text", "") for node in resource(ui, "speed_dial_label")))
    print("PASS: speed dial offers and saves the account-less contact", flush=True)


# Calls first, contacts later: (number in the call log, [(contact, its number)], the name the call must then show).
OLDER_CALLS = (
    ("+12025550141", [("Olda Plus", "2025550141")], "Olda Plus"),
    ("2025550142", [("Oldb Bare", "+12025550142")], "Oldb Bare"),
    ("12025550143", [("Oldc One", "(202) 555-0143")], "Oldc One"),
    ("(202) 555-0144", [("Oldd Marks", "+1 202-555-0144")], "Oldd Marks"),
    ("2025550145", [("Olde Twice", "202-555-0145"), ("Olde Twice", "+12025550145")], "Olde Twice"),
    ("+12025550146", [("Oldf Anna", "2025550146"), ("Oldf Boris", "2025550146")], "Oldf Anna / Oldf Boris"),
)


def recent_names(rows_wanted):
    """The titles of the newest calls, top to bottom, moving down the list with the D-pad."""
    names = []
    for _ in range(3 * rows_wanted):
        for node in resource(wait_until("the call history", lambda ui: resource(ui, "item_recents_name")), "item_recents_name"):
            if node.get("text", "") not in names:
                names.append(node.get("text", ""))
        if len(names) >= rows_wanted + 2:
            break
        key("DPAD_DOWN")
        time.sleep(0.4)
    return names


def assert_older_calls_named(when):
    first = OLDER_CALLS[0][2]
    wait_until(f"the name of an older call {when}", lambda ui: any(
        first in node.get("text", "") for node in resource(ui, "item_recents_name")), seconds=45)
    time.sleep(3)
    names = recent_names(len(OLDER_CALLS))
    print(f"Recent calls {when}:", names, flush=True)
    for number, _, wanted in OLDER_CALLS:
        assert any(wanted in name for name in names), f"{number} lacks the name {wanted!r} {when}: {names}"
        assert not any(digits(name).endswith(digits(number)[-10:]) for name in names), f"{number} is unnamed {when}: {names}"
    print(f"PASS: older calls in every number format show their contacts' names {when}", flush=True)


def warm_history_keeps_name_and_type():
    """Already authorized warm history should not flash its known caller as a number."""
    number, _, wanted = OLDER_CALLS[0]
    suffix = digits(number)[-10:]

    def inspect(ui, strict=True):
        # ShomerDump is an instantaneous accessibility sample, not a pixel/frame-rate benchmark.
        names = resource(ui, "item_recents_name")
        if strict:
            assert not any(digits(node.get("text", "")).endswith(suffix) for node in names), \
                "Warm history flashed the known caller as raw digits"
        for index, node in enumerate(ui):
            if node in names and wanted in node.get("text", ""):
                for detail in ui[index + 1:]:
                    if detail.get("resource-id", "").endswith(":id/item_recents_name"):
                        break
                    if detail.get("resource-id", "").endswith(":id/item_recents_date_time"):
                        mobile = "Mobile" in detail.get("text", "")
                        if strict:
                            assert mobile, "Warm caller lost its Mobile label"
                        return mobile
        return False

    # Cold startup is allowed to show a safe number while the first index builds.
    wait_until("known caller name and mobile type", lambda ui: inspect(ui, strict=False), seconds=45)
    def perf_counts():
        try:
            pid = shell("pidof", PACKAGE).split()[0]
            records = adb("logcat", "-d", "--pid=" + pid, "-s", "PhonePerf:D", "*:S")
            return {name: int(value) for name, value in re.findall(r"PhonePerf:\s+([a-z_]+)=(\d+)", records)}
        except (IndexError, subprocess.SubprocessError):
            return {}
    # Wait for the *final* authorized page rather than merely an early named row.
    deadline = time.monotonic() + 15
    while time.monotonic() < deadline and perf_counts().get("recents_cache_store", 0) == 0:
        time.sleep(.3)
    assert perf_counts().get("recents_cache_store", 0) > 0, "No observer-authorized public page stored"
    # Settle any actual missed-call read flags before measuring an unchanged return.
    time.sleep(.7)
    before = perf_counts()
    process = shell("pidof", PACKAGE).split()[0]
    returns = []
    for _ in range(3):
        settle_home()
        assert shell("pidof", PACKAGE).split()[0] == process, "Expected the same process while Phone is stopped"
        tick = time.monotonic()
        launcher()
        first = snapshot()
        assert inspect(first), "First warm Home/launcher sample did not contain the known caller and Mobile label"
        returns.append(round((time.monotonic() - tick) * 1000))
        assert shell("pidof", PACKAGE).split()[0] == process
        # Let background contact proof complete; should not start another call-log read.
        time.sleep(.6)
    after_home = perf_counts()
    assert after_home.get("recents_cached_publish", 0) >= before.get("recents_cached_publish", 0) + 3, (before, after_home)
    assert after_home.get("recents_provider_read", 0) == before.get("recents_provider_read", 0), (before, after_home)
    print(f"PASS: same-PID Home/launcher history names and phone type in first sampled frame; zero extra call-log scans; UI sampling {returns} ms", flush=True)
    query = suffix[-4:]
    durations = []
    for _ in range(3):
        key("SOFT_RIGHT")  # Main's own Dialpad, retains the same foreground process and current index.
        wait_until("empty dialpad launched from warm history", lambda ui: has_number(ui, ""))
        tick = time.monotonic()
        for digit in query:
            key(digit)
        wait_until("same latest synthetic dialpad result after entering Recents", lambda ui:
                   has_number(ui, query) and shows(ui, wanted) and resource(ui, "dialpad_list"))
        durations.append(round((time.monotonic() - tick) * 1000))
        for _ in query:
            key("DEL")
        wait_until("empty dialpad before returning to Recents", lambda ui: has_number(ui, ""))
        key("BACK")
        until = time.monotonic() + 12
        observed = 0
        while time.monotonic() < until and observed < 4:
            try:
                observed += int(inspect(snapshot()))
            except (ET.ParseError, subprocess.SubprocessError):
                pass
        assert observed == 4, "Warm history did not restore its named caller"

    # A new older call invalidates CallLog, not the clean caller index. Same visible
    # known caller should keep its label/type during the provider observer refresh.
    now = int(shell("date", "+%s")) * 1000
    shell("su", "0", "content", "insert", "--uri", "content://call_log/calls",
          "--bind", "number:s:5550198", "--bind", f"date:l:{now - 3600000}",
          "--bind", "type:i:2", "--bind", "duration:i:3", "--bind", "presentation:i:1", "--bind", "new:i:0")
    until = time.monotonic() + 8
    observed = 0
    while time.monotonic() < until:
        try:
            observed += int(inspect(snapshot()))
        except (ET.ParseError, subprocess.SubprocessError):
            pass
    assert observed > 0
    after = perf_counts()
    counts = {name: after.get(name, 0) - before.get(name, 0) for name in
              ("index_build", "index_reuse", "dialpad_warm_public", "dialpad_publish",
               "recents_warm_publish", "recents_raw_publish", "recents_warm_final", "recents_abandoned")}
    print(f"TIMING (emulator key injection/UI sampling, not on-device latency): warm dialpad sequences {durations} ms", flush=True)
    print(f"COUNTS (debug, synthetic warm sequence): {counts}", flush=True)
    print("PASS: warm Recents retained known caller name and Mobile label on repeated keypad return and call-log observer refresh", flush=True)

    # Actual source and membership invalidations while Phone is stopped, not
    # a synthetic generation assertion. The old public label must disappear
    # on return after a real Contacts provider rename.
    stored = rows(content("query", "--uri", CONTACTS + "raw_contacts", "--projection", "_id",
                          "--where", quoted("display_name='" + wanted + "'")))
    assert len(stored) == 1, stored
    raw_id = int(re.search(r"_id=(\d+)", stored[0]).group(1))
    def rename_fixture(given, middle, family):
        # StructuredName components must be updated together. Updating only
        # DISPLAY_NAME lets ContactsProvider retain a previously parsed middle name.
        name = " ".join(part for part in (given, middle, family) if part)
        content("update", "--uri", CONTACTS + "data", "--bind", "data1:s:" + quoted(name),
                "--bind", "data2:s:" + quoted(given), "--bind", "data3:s:" + quoted(family),
                "--bind", "data5:s:" + quoted(middle),
                "--where", quoted(f"raw_contact_id={raw_id} AND mimetype='vnd.android.cursor.item/name'"))
        observed = rows(content("query", "--uri", CONTACTS + "raw_contacts", "--projection", "display_name",
                                "--where", quoted(f"_id={raw_id}")))
        assert len(observed) == 1 and observed[0].endswith("display_name=" + name), observed
        return name

    settle_home()
    revised = rename_fixture("Olda", "Warm", "Revised")
    launcher()
    def revised_only(ui):
        assert not shows(ui, wanted), "Background-renamed contact flashed the old cached public label"
        return shows(ui, revised)
    wait_until("updated public label after actual background rename", revised_only, seconds=45)

    prior_store = perf_counts().get("recents_cache_store", 0)
    settle_home()
    newest = int(shell("date", "+%s")) * 1000 + 2000
    shell("su", "0", "content", "insert", "--uri", "content://call_log/calls",
          "--bind", "number:s:5550188", "--bind", f"date:l:{newest}",
          "--bind", "type:i:2", "--bind", "duration:i:1", "--bind", "presentation:i:1", "--bind", "new:i:0")
    launcher()
    def new_call(ui):
        return any(digits(n.get("text", "")) == "5550188" for n in resource(ui, "item_recents_name"))
    wait_until("new call inserted while Phone stopped", new_call, seconds=30)
    # Ensure the newly inserted call is represented by a retained final page,
    # not just by a transient early result, before challenging that cache.
    deadline = time.monotonic() + 15
    while time.monotonic() < deadline and perf_counts().get("recents_cache_store", 0) <= prior_store:
        time.sleep(.3)
    assert perf_counts().get("recents_cache_store", 0) > prior_store, "No final retained page after actual call insertion"
    settle_home()
    where = quoted(f"number='5550188' AND date={newest}")
    def stored_call():
        return rows(shell("su", "0", "content", "query", "--uri", "content://call_log/calls",
                          "--projection", "_id", "--where", where))
    assert len(stored_call()) == 1, "Fixture call missing before delete"
    reads_before_delete = perf_counts().get("recents_provider_read", 0)
    shell("su", "0", "content", "delete", "--uri", "content://call_log/calls", "--where", where)
    assert not stored_call(), "Provider did not delete the exact synthetic row"
    launcher()
    # Android can defer observer dispatch to a background UID. Warm UI must
    # not block on a provider query merely to race this system notification.
    # Require real membership invalidation, then forbid any resurrection in
    # subsequent frames; no arbitrary sleep can substitute for that proof.
    def deletion_visible(ui):
        names = resource(ui, "item_recents_name")
        return (bool(names) and shows(ui, revised) and not new_call(ui) and
                perf_counts().get("recents_provider_read", 0) > reads_before_delete)
    wait_until("observer refresh removes exact deleted background call", deletion_visible, seconds=35)
    for _ in range(4):
        sample = snapshot()
        assert not new_call(sample), "Observer-invalidated call resurrected after a fresh provider scan"
    print("PASS: verified provider deletion triggered a new observer-driven scan and removed the cached row", flush=True)
    assert shell("pidof", PACKAGE).split()[0] == process
    # Preserve the original fixture expectations for assert_older_calls_named().
    assert rename_fixture("Olda", "", "Plus") == wanted
    wait_until("original synthetic contact restored", lambda ui: shows(ui, wanted))
    print("PASS: real background Contacts rename and CallLog insert/delete invalidate retained data without stale identity", flush=True)


def older_calls_get_names_after_an_import():
    shell("am", "force-stop", PACKAGE)
    now = int(shell("date", "+%s")) * 1000
    for age, (number, _, _) in enumerate(OLDER_CALLS, start=1):
        # As root: the shell user may not write the call log. Newest first in the order above.
        shell("su", "0", "content", "insert", "--uri", "content://call_log/calls",
              "--bind", "number:s:" + quoted(number), "--bind", f"date:l:{now - age * 1000}", "--bind", "type:i:1",
              "--bind", "duration:i:30", "--bind", "presentation:i:1", "--bind", "new:i:0")
    launcher()
    wait_until("the older call without a name", lambda ui: any(
        digits(node.get("text", "")).endswith("2025550141") for node in resource(ui, "item_recents_name")))
    time.sleep(5)
    ui = wait_until("the call history still open", lambda ui: resource(ui, "item_recents_name"))
    assert not shows(ui, OLDER_CALLS[0][2]), "The call has a name before its contact exists"

    # Phone stays open on Recent calls while the contacts arrive.
    for _, contacts, _ in OLDER_CALLS:
        for name, number in contacts:
            add_accountless_contact(name, number)
    assert_older_calls_named("with the list left open")
    shell("am", "force-stop", PACKAGE)
    launcher()
    warm_history_keeps_name_and_type()
    assert_older_calls_named("after reopening Phone")


def large_contact_index_rapid_edits_and_revocation():
    """One native 1,000-card batch, live observer invalidation and exact final-key ownership."""
    # Debug APK only; the fixture activity requires DUMP, refuses real hardware and uses fixed synthetic data.
    shell("pm", "grant", PACKAGE, "android.permission.WRITE_CONTACTS")
    shell("pm", "grant", PACKAGE, "android.permission.READ_CONTACTS")
    shell("am", "force-stop", PACKAGE)
    start("-n", PACKAGE + "/com.shomer.phone.testing.ContactsFixtureActivity")
    wait_until("1000 synthetic provider cards created", lambda ui: shows(ui, "CI fixture contacts ready 1000"),
               seconds=180)
    # A valid detail suggestion requires a live Android aggregate, not an unaggregated raw-only row.
    def fixture_aggregate_ready(ui):
        stored = rows(content("query", "--uri", CONTACTS + "raw_contacts", "--projection", "contact_id",
                              "--where", quoted("display_name='Vvx Fixture Target'")))
        found = re.search(r"contact_id=(\d+)", stored[0]) if len(stored) == 1 else None
        return found is not None and int(found.group(1)) > 0
    wait_until("fixture target has a positive Android aggregate ID", fixture_aggregate_ready, seconds=30)
    shell("am", "force-stop", PACKAGE)
    target = "922000987651"
    # Enter the broad query, then rapidly extend/backspace; old result work cannot replace final rows.
    start("-a", "android.intent.action.DIAL", "-d", "tel:922000", "-p", PACKAGE)
    wait_until("broad 1000-contact query", lambda ui: has_number(ui, "922000"))
    tick = time.monotonic()
    for digit in "987651":
        key(digit)
    key("DEL")
    key("1")
    wait_until("only the final exact number receives its result", lambda ui:
               has_number(ui, target) and shows(ui, "Vvx Fixture Target")
               and not shows(ui, "Qxz Fixture"), seconds=45)
    print(f"TIMING (emulator/UI sampling only): rapid dialpad sequence + final row {(time.monotonic()-tick)*1000:.0f} ms", flush=True)

    # True app background, not a transition between Phone screens. Verify that the
    # original process actually kept the public index and re-proved it on return.
    def perf_count(event, pid):
        records = adb("logcat", "-d", "--pid=" + pid, "-s", "PhonePerf:D", "*:S")
        return max((int(value) for value in re.findall(r"PhonePerf:\s+" + event + r"=(\d+)", records)), default=0)

    pid = shell("pidof", PACKAGE).split()[0]
    prior_stops = perf_count("index_public_retained_background", pid)
    prior_reuses = perf_count("index_public_retained", pid)
    deadline = time.monotonic() + 30
    while time.monotonic() < deadline and perf_count("index_retained_full", pid) == 0:
        time.sleep(.1)
    prior_bulk = perf_count("index_bulk_contacts", pid)
    assert prior_bulk > 0 and perf_count("index_retained_full", pid) > 0, "Cold 1000-card index did not use bulk reader and complete projection"
    settle_home()
    assert shell("pidof", PACKAGE).split()[0] == pid, "Phone process died during the true-background fixture"
    assert perf_count("index_public_retained_background", pid) > prior_stops, "No bounded public index retained on last stop"
    start("-a", "android.intent.action.DIAL", "-d", "tel:" + target, "-p", PACKAGE)
    wait_until("same public result after a true background and fresh proof", lambda ui:
               has_number(ui, target) and shows(ui, "Vvx Fixture Target"), seconds=45)
    assert shell("pidof", PACKAGE).split()[0] == pid, "Phone process died before return"
    assert perf_count("index_public_retained", pid) > prior_reuses, "Return did not re-prove the retained public index"
    assert perf_count("index_bulk_contacts", pid) == prior_bulk, "Unchanged warm return repeated the full contact data query"
    print("PASS: same-process public T9 index retained after Home and freshly proved on return without a second rich read", flush=True)

    # The same provider card changes while the dialpad remains open. Cached labels must not persist.
    stored = rows(content("query", "--uri", CONTACTS + "raw_contacts", "--projection", "_id",
                          "--where", quoted("display_name='Vvx Fixture Target'")))
    assert len(stored) == 1, stored
    raw = int(re.search(r"_id=(\d+)", stored[0]).group(1))
    content("update", "--uri", CONTACTS + "data", "--bind", "data1:s:" + quoted("Vvx Fixture Revised"),
            "--where", quoted(f"raw_contact_id={raw} AND mimetype='vnd.android.cursor.item/name'"))
    wait_until("revised contact while dialpad stays open", lambda ui:
               has_number(ui, target) and shows(ui, "Vvx Fixture Revised") and not shows(ui, "Vvx Fixture Target"))
    print("PASS: 1000-card dialpad rapid search and live contact revision", flush=True)

    # A background change must not briefly restore an obsolete label from memory,
    # even when the Phone process itself never dies.
    settle_home()
    assert shell("pidof", PACKAGE).split()[0] == pid, "Phone process died before background provider revision"
    background_update = content("update", "--uri", CONTACTS + "data", "--bind", "data1:s:" + quoted("Vvx Fixture Background"),
            "--where", quoted(f"raw_contact_id={raw} AND mimetype='vnd.android.cursor.item/name'"))
    start("-a", "android.intent.action.DIAL", "-d", "tel:" + target, "-p", PACKAGE)
    def fresh_background_label(ui):
        if shows(ui, "Vvx Fixture Revised"):
            print("Background rename provider result:", background_update, flush=True)
            print("Obsolete synthetic label nodes:", [n.get("resource-id", "") for n in ui
                  if "Vvx Fixture Revised" in n.get("text", "")], flush=True)
            print("PhonePerf events:", adb("logcat", "-d", "--pid=" + pid, "-s",
                  "PhonePerf:D", "*:S").splitlines()[-30:], flush=True)
        assert not shows(ui, "Vvx Fixture Revised"), "Retained index flashed the obsolete background label"
        return has_number(ui, target) and shows(ui, "Vvx Fixture Background")
    wait_until("fresh public label after background provider change", fresh_background_label, seconds=45)
    assert shell("pidof", PACKAGE).split()[0] == pid, "Phone process died during background revision"
    print("PASS: background provider revision invalidates retained label before display", flush=True)

    # Android revokes permission and may kill the process. Reopening never restores the old label.
    shell("pm", "revoke", PACKAGE, "android.permission.READ_CONTACTS")
    start("-a", "android.intent.action.DIAL", "-d", "tel:" + target, "-p", PACKAGE)
    wait_until("unlabelled dialer after permission revocation", lambda ui:
               has_number(ui, target) and not shows(ui, "Vvx Fixture Revised") and not shows(ui, "Vvx Fixture Background"))
    shell("pm", "grant", PACKAGE, "android.permission.READ_CONTACTS")
    shell("am", "force-stop", PACKAGE)
    start("-a", "android.intent.action.DIAL", "-d", "tel:" + target, "-p", PACKAGE)
    wait_until("contact available after new permission grant", lambda ui:
               has_number(ui, target) and shows(ui, "Vvx Fixture Background"))
    print("PASS: dialpad contact cache respects Android permission revocation and new grant", flush=True)


def exact_number_history_large_log():
    # A real Android call-log provider fixture. Calls are just synthetic provider rows;
    # the modem/network is not used. Two unrelated rows deliberately share the suffix
    # or use restricted presentation, and two exact matches are older than page one.
    shell("pm", "grant", PACKAGE, "android.permission.WRITE_CALL_LOG")
    shell("pm", "grant", PACKAGE, "android.permission.READ_CALL_LOG")
    shell("am", "force-stop", PACKAGE)
    start("-n", PACKAGE + "/com.shomer.phone.testing.CallHistoryFixtureActivity")
    wait_until("1200 synthetic call-log rows", lambda ui: shows(ui, "CI history fixture ready 1200"), seconds=120)
    shell("am", "force-stop", PACKAGE)
    launcher()
    current = wait_until("latest selected exact number in call history", lambda ui:
        any(digits(node.get("text", "")) == "12025550991" for node in resource(ui, "item_recents_name")), seconds=45)
    # Initial focus is the first actual row as usual; opening options performs no call.
    selected = next(node.get("text") for node in resource(current, "item_recents_name")
                    if digits(node.get("text", "")) == "12025550991")
    wait_until("selected newest row focus", lambda ui: highlighted(ui, selected))
    key("DPAD_CENTER")
    tick = time.monotonic()
    choose("All calls with this number", steps=18)
    result = wait_until("only the three exact calls in number history", lambda ui:
        any(node.get("text", "").startswith("3 calls, talk time") for node in resource(ui, "number_history_summary")), seconds=30)
    elapsed = (time.monotonic() - tick) * 1_000
    assert resource(result, "number_history_list")
    assert all("442025550991" not in digits(node.get("text", "")) for node in resource(result, "item_recents_name")), result
    print(f"PASS: exact number history over 1200 live rows excludes same-suffix and restricted calls, Android UI sampling {elapsed:.0f} ms", flush=True)
    print("PhonePerf history counters:", adb("logcat", "-d", "-s", "PhonePerf:D", "*:S").splitlines()[-30:], flush=True)
    key("BACK")



if __name__ == "__main__":
    main()

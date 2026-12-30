"""Hold, speed dial and the contact picker on the CI emulator: python3 features_smoke.py debug|release|old APK

debug and release run the same checks; debug adds calls that Android reports as not holdable, from the pretend line that
only debug builds have. old shows the speed dial failure of a release before 0.1.5.
"""
import json
import os
import re
import struct
import subprocess
import sys
import time
import traceback

from android_smoke import (PACKAGE, adb, add_accountless_contact, add_mediatek_local_account_row, bounds, choose,
                           digits, highlighted, key, number_field, resource, resumed_activity, shell,
                           shows, snapshot, start, wait_for_call_screen, wait_for_default_dialer, wait_until,
                           settle_home, handoff_event_marker, assert_no_home_resume)

from hold_message import message_box_visible

BUILD, APK = sys.argv[1:3]
SCREENS = os.path.join(os.environ["RUNNER_TEMP"], "phone-features")
WYZE, WYZE_NUMBER = "Wyze Imported", "2025551001"
LONG = "Avraham Yitzchok Rosenberg-Goldstein Plumbing"
PEOPLE = ((LONG, "2025551010"), ("Bella Baker", "2025551011"), ("Chaim Cohen", "2025551012"),
          ("Dovid Deutsch", "2025551013"), ("Esther Elias", "2025551014"), ("Feivel Fried", "2025551015"),
          ("Gitty Gross", "2025551016"), ("Wendy Weiss", "2025551017"), (WYZE, WYZE_NUMBER))
TYPED = "8455550143"
FIRST, SECOND = "5550123", "5550124"
UNASSIGNED = "Not assigned"
SPEED_DIAL = PACKAGE + "/com.shomer.phone.activities.ManageSpeedDialActivity"
FAKE_LINE = PACKAGE + "/com.shomer.phone.testing.FakeLineService"


def passed(text):
    print(f"PASS ({BUILD}): {text}", flush=True)


def shot(name):
    os.makedirs(SCREENS, exist_ok=True)
    with open(os.path.join(SCREENS, f"{BUILD}-{name}.png"), "wb") as out:
        out.write(subprocess.check_output(("adb", "exec-out", "screencap", "-p"), timeout=25))


def node(nodes, name):
    found = resource(nodes, name)
    return found[0] if found else {}


def install():
    for package in ("com.shomer.phone.debug", "com.shomer.phone"):
        subprocess.run(("adb", "uninstall", package), stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=60)
    subprocess.check_call(("adb", "install", APK), timeout=180)
    shell("cmd", "role", "add-role-holder", "android.app.role.DIALER", PACKAGE)
    wait_for_default_dialer()
    # The emulator's own dialer would answer some of the same keys.
    subprocess.run(("adb", "shell", "pm", "disable-user", "--user", "0", "com.android.dialer"), timeout=25)
    if shell("content", "query", "--uri", "content://com.android.contacts/raw_contacts").count("Row: ") < len(PEOPLE):
        add_mediatek_local_account_row()
        for name, number in PEOPLE:
            add_accountless_contact(name, number)


def focus(text, moves=("TAB",), steps=8):
    """Bring the highlight to a dialog button or row, whatever its capitals."""
    for step in range(steps * len(moves)):
        ui = snapshot()
        real = next((n["text"] for n in ui if n.get("text", "").lower() == text.lower()), None)
        if real and highlighted(ui, real):
            return
        key(moves[step % len(moves)])
        time.sleep(0.4)
    shot("no-focus")
    raise AssertionError(f"No highlight on {text!r}: {[n['text'] for n in snapshot() if n.get('text')]}")


# ---- speed dial ----

def open_slots(slot=None):
    shell("am", "force-stop", PACKAGE)
    extra = () if slot is None else ("--ei", "com.shomer.phone.extra.SPEED_DIAL_SLOT", str(slot))
    output = shell("su", "0", "am", "start", "-W", "-n", SPEED_DIAL, *extra)  # not exported, so as root
    assert "Status: ok" in output and "Error:" not in output, output


def slot_text(ui, slot):
    return next((n["text"] for n in resource(ui, "speed_dial_label")
                 if re.match(rf"\D*{slot}\b", n.get("text", ""))), "")


def wait_for_slot(slot, wanted):
    def ready(ui):
        if resource(ui, "speed_dial_label") and not slot_text(ui, slot):
            key("DPAD_DOWN")  # further down the list
        return wanted in slot_text(ui, slot)
    wait_until(f"{wanted!r} on speed dial {slot}", ready, 40)


def open_picker(slot):
    open_slots(slot)
    source_choice("Choose a contact")
    return wait_until("the contact picker", lambda ui: resource(ui, "select_contact_list") and shows(ui, "Bella Baker"))


def source_choice(text):
    ui = wait_until("the slot's dialog", lambda ui: shows(ui, "Choose a contact") or shows(ui, "Change number")
                    or shows(ui, "CHANGE NUMBER"))
    if not shows(ui, "Choose a contact"):
        focus("Change number")
        key("DPAD_CENTER")
        wait_until("the ways to set a slot", lambda ui: shows(ui, "Choose a contact"))
    time.sleep(1)  # the contacts load behind the dialog
    choose(text)


def type_number(slot, number):
    open_slots(slot)
    source_choice("Type a number")
    wait_until("the number field", lambda ui: any(n.get("class", "").endswith("EditText") for n in ui))
    shell("input", "text", number)
    wait_until("the typed number", lambda ui: any(digits(n.get("text", "")) == number for n in ui))
    focus("OK")
    key("DPAD_CENTER")


def number_keyboard():
    """The event file of an input device that has the number keys (codes 2 to 11)."""
    listing = shell("su", "0", "getevent", "-p")
    for part in re.split(r"add device \d+: ", listing)[1:]:
        keys = re.search(r"KEY \(0001\):((?:\s+[0-9a-f]{4}\b)+)", part)
        if keys and {f"{code:04x}" for code in range(2, 12)} <= set(keys.group(1).split()):
            return part.split()[0]
    print("No input device with number keys, so a USB-style one is plugged in for the press. Listed:\n" + listing, flush=True)
    return None


# A plain HID keyboard: one byte of modifiers, one spare, six keys
HID_KEYBOARD = [5, 1, 9, 6, 161, 1, 5, 7, 25, 224, 41, 231, 21, 0, 37, 1, 117, 1, 149, 8, 129, 2, 149, 1, 117, 8, 129, 1,
                149, 6, 117, 8, 21, 0, 37, 101, 5, 7, 25, 0, 41, 101, 129, 0, 192]


def hold_key(digit):
    """A real press held down for longer than a long press, on an input device: "input keyevent" lets go at once."""
    device = number_keyboard()
    if device:
        code = 11 if digit == "0" else int(digit) + 1
        shell("su", "0", "sh", "-c", f"'sendevent {device} 1 {code} 1; sendevent {device} 0 0 0; sleep 1.5; "
                                     f"sendevent {device} 1 {code} 0; sendevent {device} 0 0 0'")
        return
    usage = 39 if digit == "0" else 29 + int(digit)
    steps = ({"command": "register", "name": "CI keypad", "vid": 6353, "pid": 11297, "descriptor": HID_KEYBOARD},
             {"command": "delay", "duration": 4000},  # Android opens it and the dialpad settles
             {"command": "report", "report": [0, 0, usage, 0, 0, 0, 0, 0]},
             {"command": "delay", "duration": 1500},
             {"command": "report", "report": [0] * 8},
             {"command": "delay", "duration": 1500})
    subprocess.run(("adb", "shell", "hid", "-"), input="\n".join(json.dumps({"id": 1, **step}) for step in steps),
                   text=True, check=True, timeout=40)


def modem():
    """{number: state} of the calls on the emulator's modem."""
    calls = {}
    for line in adb("emu", "gsm", "list").splitlines():
        match = re.search(r"(?:to|from)\s+(\S+)\s*:\s*(\w+)", line)
        if match:
            calls[digits(match.group(1))] = match.group(2)
    return calls


def wait_for_modem(wanted, seconds=20):
    deadline = time.monotonic() + seconds
    while (seen := modem()) != wanted:
        assert time.monotonic() < deadline, f"The modem has {seen}, not {wanted}"
        time.sleep(0.5)


def end_calls():
    for number in modem():
        adb("emu", "gsm", "cancel", number)
    deadline = time.monotonic() + 20
    while time.monotonic() < deadline and "mCallState=0" not in shell("dumpsys", "telephony.registry"):
        time.sleep(0.5)
    time.sleep(4)


def dial_by_holding(digit, number):
    # The launcher opens a NEW_TASK keypad, so there may be no Phone Main
    # under it. That is the actual no-Home-gap scenario; existing calls use
    # only the offline emulator modem and already exercise speed-dial holds.
    settle_home()
    start("-a", "android.intent.action.DIAL", "-p", PACKAGE)
    wait_until("the empty dialpad", number_field)
    time.sleep(1.5)
    before_handoff = handoff_event_marker()
    hold_key(digit)
    deadline = time.monotonic() + 20
    while time.monotonic() < deadline and number not in modem():
        time.sleep(0.5)
    shot(f"hold-{digit}-dials")
    assert number in modem(), f"Holding {digit} did not call {number}: {modem()}, {resumed_activity()!r}"
    wait_for_call_screen("speed dial outgoing destination")
    assert_no_home_resume(before_handoff, "CallActivity", "keypad to outgoing CallActivity")
    end_calls()


def speed_dial():
    open_picker(5)
    for digit in "9993":
        key(digit)
    wait_until("Wyze on the first row", lambda ui: highlighted(ui, WYZE))
    key("DPAD_CENTER")
    wait_for_slot(5, WYZE)
    shot("speed-dial-contact-saved")
    type_number(6, TYPED)
    wait_for_slot(6, TYPED)
    passed("a contact and a typed number are saved on slots 5 and 6")

    open_picker(6)
    focus("Bella Baker", ("DPAD_DOWN",))
    key("SOFT_LEFT")
    wait_for_slot(6, "Bella Baker")
    type_number(7, TYPED)
    wait_for_slot(7, TYPED)
    passed("a slot is changed, and the others keep what they had")

    open_slots()
    wait_for_slot(5, WYZE)
    wait_for_slot(6, "Bella Baker")
    wait_for_slot(7, TYPED)
    passed("the slots are still there after a restart of the app")
    dial_by_holding("5", WYZE_NUMBER)
    dial_by_holding("7", TYPED)
    passed("holding 5 and 7 on the dialpad calls them")

    open_slots(5)
    wait_until("the slot's dialog", lambda ui: shows(ui, "Speed dial 5"))
    focus("Clear")
    key("DPAD_CENTER")
    wait_until("the question", lambda ui: shows(ui, "Clear these speed dial slots"))
    focus("Clear")
    key("DPAD_CENTER")
    wait_for_slot(5, UNASSIGNED)
    open_slots()
    wait_for_slot(5, UNASSIGNED)
    wait_for_slot(6, "Bella Baker")
    passed("a slot is cleared, for good")


# ---- picker ----

def names(ui):
    return [n["text"] for n in resource(ui, "pick_contact_name")]


def picker():
    ui = open_picker(5)
    ui = wait_until("the highlight on the first row", lambda ui: names(ui) and highlighted(ui, names(ui)[0]))
    shot("picker")
    height = bounds(node(ui, "select_contact_list"))[3]
    whole = [n for n in resource(ui, "pick_contact_number") if bounds(n)[3] <= height]
    assert names(ui)[0] == LONG and len(whole) >= 5, (names(ui), len(whole))
    assert node(ui, "softkey_left").get("text") == "Select" and node(ui, "softkey_right").get("text") == "Cancel", ui
    assert not resource(ui, "letter_fastscroller"), "The A-B-C index is back"
    left, _, right, _ = bounds(resource(ui, "pick_contact_name")[0])
    assert right - left >= 200, f"Names get only {right - left} of 240 pixels"
    passed(f"the picker shows {len(whole)} whole rows, the first one highlighted")

    for digit in "9993":
        key(digit)
    wait_until("the keypad search", lambda ui: names(ui) == [WYZE] and highlighted(ui, WYZE)
               and node(ui, "contact_search_field").get("text") == "9993")
    shot("picker-typed")
    for _ in "9993":
        key("DEL")
    wait_until("the whole list again", lambda ui: names(ui)[:1] == [LONG] and highlighted(ui, LONG))
    for digit in "000":
        key(digit)
    wait_until("no result", lambda ui: node(ui, "contacts_empty_placeholder").get("focused") == "true")
    shot("picker-nothing")
    key("BACK")
    wait_until("the whole list after Back", lambda ui: names(ui)[:1] == [LONG] and highlighted(ui, LONG))
    passed("number keys search at once, Delete and Back take it back")

    for _ in range(len(PEOPLE) + 3):
        key("DPAD_DOWN")
    wait_until("the highlight on the last row", lambda ui: highlighted(ui, WYZE))
    shot("picker-last")
    for _ in range(len(PEOPLE) - 1):
        key("DPAD_UP")
    wait_until("the highlight on the first row again", lambda ui: highlighted(ui, LONG))
    shell("settings", "put", "secure", "show_ime_with_hard_keyboard", "1")
    key("DPAD_UP")
    wait_until("the search field", lambda ui: node(ui, "contact_search_field").get("focused") == "true")
    time.sleep(3)
    shot("picker-search")
    shell("input", "text", "wen")
    wait_until("the letter search", lambda ui: names(ui) == ["Wendy Weiss"])
    key("DPAD_DOWN")
    wait_until("the result highlighted", lambda ui: highlighted(ui, "Wendy Weiss"))
    shell("settings", "put", "secure", "show_ime_with_hard_keyboard", "0")
    key("BACK")
    wait_until("the whole list after the search", lambda ui: names(ui)[:1] == [LONG] and highlighted(ui, LONG))
    passed("Up from the first row searches by letters, Down goes to the result")

    key("SOFT_RIGHT")
    wait_until("the slots", lambda ui: not resource(ui, "select_contact_list") and slot_text(ui, 5))
    wait_for_slot(5, UNASSIGNED)
    passed("the right key leaves without choosing")


# ---- hold ----

def answer(number):
    wait_until(f"{number} ringing", lambda ui: resource(ui, "call_accept") and number in digits(
        "".join(n.get("text", "") for n in ui)))
    time.sleep(1.5)  # keys that could have woken the display are skipped at first
    key("CALL")


def on_hold(ui):
    return bool(resource(ui, "hold_status_label"))


def call_running(ui):
    return resource(ui, "call_dpad_diamond") and re.search(r"\d\d:\d\d", node(ui, "call_status_label").get("text", ""))


def dimmed():
    """Ten seconds without a key lower the call screen's light; the next key then only brings it back."""
    windows = shell("dumpsys", "window", "windows").split("Window #")
    return any("CallActivity" in window.splitlines()[0] and re.search(r"sbrt=0?\.05", window) for window in windows if window)


def menu_row(text):
    if dimmed():
        print("the call screen is dimmed: one key to wake it first", flush=True)
        key("SOFT_LEFT")
        time.sleep(0.5)
        assert not dimmed(), "A key did not bring the light back"
    key("SOFT_LEFT")
    return wait_until(f"{text!r} in the menu", lambda ui: any(n.get("text") == text for n in ui))


def hold_and_resume(check, prepare_arrow=None):
    """Both ways: the right arrow, then the menu."""
    wait_until("the running call", call_running)
    if prepare_arrow is None:
        time.sleep(1.5)
    else:
        prepare_arrow(False)
    key("DPAD_RIGHT")
    wait_until("the held call", on_hold)
    check("held")
    shot("held")
    if prepare_arrow is not None:
        prepare_arrow(True)
    key("DPAD_RIGHT")
    wait_until("the resumed call", lambda ui: call_running(ui) and not on_hold(ui))
    check("active")
    menu_row("Hold call")
    shot("menu-hold")
    choose("Hold call")
    wait_until("the call held from the menu", on_hold)
    check("held")
    menu_row("Resume call")
    shot("menu-resume")
    choose("Resume call")
    wait_until("the call resumed from the menu", lambda ui: call_running(ui) and not on_hold(ui))
    check("active")


def hold():
    key("HOME")
    adb("emu", "gsm", "call", FIRST)
    wait_for_call_screen("the first call")
    answer(FIRST)
    hold_and_resume(lambda state: wait_for_modem({FIRST: state}))
    passed("the right arrow and the menu hold and resume a call")

    key("DPAD_RIGHT")
    wait_until("the held call", on_hold)
    adb("emu", "gsm", "call", SECOND)
    answer(SECOND)
    wait_for_modem({FIRST: "held", SECOND: "active"})
    wait_until("both calls", lambda ui: resource(ui, "on_hold_status_holder") and call_running(ui))
    shot("two-calls")
    time.sleep(1.5)
    key("DPAD_LEFT")
    wait_for_modem({FIRST: "active", SECOND: "held"})
    shot("two-calls-swapped")
    adb("emu", "gsm", "cancel", SECOND)
    wait_for_modem({FIRST: "active"})
    wait_until("the first call alone", lambda ui: call_running(ui) and not on_hold(ui))
    passed("a second call is answered while the first is held, swapped, and ended")
    end_calls()


def line(action, *extra):
    output = shell("am", "broadcast", "-n", PACKAGE + "/com.shomer.phone.testing.FakeLineReceiver", "-a", action, *extra)
    assert "Broadcast completed" in output, output


def line_call(number, mode):
    line("call", "--es", "number", number, "--es", "mode", mode)
    wait_for_call_screen("a call on the test line")
    answer(number)


def message_showing():
    """The transient message is a box distinct from the call background."""
    raw = subprocess.check_output(("adb", "exec-out", "screencap"), timeout=25)
    width, height = struct.unpack("<II", raw[:8])
    assert (width, height) == (240, 320), (width, height)
    pixels = raw[len(raw) - width * height * 4:]
    return message_box_visible(pixels, width, height)


def wait_for_message(name, seconds):
    deadline = time.monotonic() + seconds
    while not message_showing():
        assert time.monotonic() < deadline, f"No message within {seconds} s after the hold request ({name})"
    shot(name)


def ready_fake_line_arrow(held):
    """Establish a focused, awake call window before exactly one tested arrow.

    On a fresh emulator the first incoming-call screen can take focus late.
    CallActivity intentionally consumes the first key when dimmed and ignores
    arrows inside its 700ms resume grace period. OK is a documented no-op on
    the in-call diamond, so it can reset the brightness timer without holding,
    resuming, dialing, muting or otherwise changing the call. A later right
    arrow still has to produce the requested state; never retry that arrow.
    """
    def ready(ui):
        # Android 11 DisplayContent.dump(), not the windows-only dump,
        # exposes mCurrentFocus. Keep the latter for window brightness below.
        focus = next((line for line in shell("dumpsys", "window", "displays").splitlines()
                      if "mCurrentFocus=" in line), "")
        return bool(call_running(ui)) and on_hold(ui) == held and PACKAGE in focus and "CallActivity" in focus

    wait_until("the exact call state and focused call window", ready)
    time.sleep(1.0)  # beyond the wake-key grace, including a fresh call window
    key("DPAD_CENTER")  # neutral wake/keep-awake, never a hold request
    time.sleep(1.0)
    wait_until("the same call awake with no action from OK", lambda ui: ready(ui) and not dimmed())
    # A final wait is intentionally bounded by the call's 10-second dim timer.
    assert not dimmed(), "The hold arrow would be consumed as a wake-only key"


def fake_line_failure_evidence():
    """Preserve live Telecom and focus evidence BEFORE the fake line is ended."""
    os.makedirs(SCREENS, exist_ok=True)
    try:
        shot("fake-line-live-before-cleanup")
        for label, args in (
            ("telecom", ("dumpsys", "telecom")),
            ("window", ("dumpsys", "window", "windows")),
            ("displays", ("dumpsys", "window", "displays")),
            ("logcat", ("logcat", "-d", "-t", "1200")),
        ):
            try:
                output = shell(*args)
                with open(os.path.join(SCREENS, f"{BUILD}-fake-line-{label}.txt"), "w") as out:
                    out.write(output)
                if label == "telecom":
                    events = [line.strip() for line in output.splitlines()
                              if "HOLD" in line.upper() or "test-line" in line]
                    print("Fake line Telecom hold events:", events[-30:], flush=True)
            except Exception as error:
                print(f"Could not collect {label}: {error}", flush=True)
    except Exception as error:
        print(f"Could not collect fake-line evidence: {error}", flush=True)


def hold_not_reported():
    line("register")
    user = shell("dumpsys", "user").split("serialNo=")[1].split()[0].rstrip(",")
    shell("telecom", "set-phone-account-enabled", FAKE_LINE, "test-line", user)
    try:
        key("HOME")
        line_call(FIRST, "accept")
        hold_and_resume(lambda state: None, ready_fake_line_arrow)
        passed("a call that Android reports as not holdable is held and resumed when the line takes the request")
        line("call", "--es", "number", SECOND, "--es", "mode", "accept")
        answer(SECOND)
        wait_until("both calls on the line", lambda ui: resource(ui, "on_hold_status_holder") and call_running(ui))
        shot("line-two-calls")
        passed("a second call on that line is answered and the first one stays, on hold")
        line("end")
        time.sleep(6)

        for mode in ("ignore", "fail"):
            key("HOME")
            line_call(FIRST, mode)
            ready_fake_line_arrow(False)
            assert not message_showing(), "A message shows before the hold request"
            key("DPAD_RIGHT")
            # Android tells the app nothing about a refusal, so in both cases it waits 6 seconds for the hold
            wait_for_message(f"hold-{mode}-toast", 10)
            time.sleep(4)
            wait_until("the call still running", lambda ui: call_running(ui) and not on_hold(ui))
            menu_row("Hold call")
            shot(f"hold-{mode}-menu")
            choose("Hold call")
            wait_for_message(f"hold-{mode}-again", 10)
            wait_until("the call still running", lambda ui: call_running(ui) and not on_hold(ui))
            line("end")
            time.sleep(6)
            passed(f"when the line answers hold with {mode!r}, the call goes on and Hold stays usable")
    except Exception:
        fake_line_failure_evidence()
        raise
    finally:
        line("end")
        line("unregister")


# ---- the published release before the fix ----

def old_failure():
    """0.1.4: by contact and by number, the slot stays empty."""
    open_slots(5)
    source_choice("Choose a contact")
    wait_until("the old picker", lambda ui: resource(ui, "select_contact_list") and shows(ui, "Bella Baker"))
    shot("picker")
    choose("Bella Baker")
    time.sleep(1.5)
    shot("contact-toast")
    wait_for_slot(5, UNASSIGNED)
    type_number(5, TYPED)
    time.sleep(1.5)
    shot("number-toast")
    wait_for_slot(5, UNASSIGNED)
    time.sleep(3)
    wait_for_slot(5, UNASSIGNED)
    print(f"SHOWN: {os.path.basename(APK)} saves neither a contact nor a typed number", flush=True)


def native_flip_answer_setting():
    # This is a disposable AOSP emulator. Exercise the same real Global read/write code
    # with the exact known TCL identity injected only by the DUMP-protected debug receiver.
    name = "flip_open_to_answer_call"
    receiver = PACKAGE + "/com.shomer.phone.testing.NativeFlipAnswerFixtureReceiver"
    grant = "android.permission.WRITE_SECURE_SETTINGS"
    original = shell("settings", "get", "global", name)
    try:
        shell("settings", "put", "global", name, "1")
        shell("pm", "grant", PACKAGE, grant)
        result = shell("am", "broadcast", "-n", receiver)
        assert "result=1" in result and "PASS real Global off on and unrelated device untouched" in result, result
        assert shell("settings", "get", "global", name) == "1"
        shell("pm", "revoke", PACKAGE, grant)
        result = shell("am", "broadcast", "-n", receiver, "--ez", "denied", "true")
        assert "result=1" in result and "PASS denied native write preserves system setting" in result, result
        assert shell("settings", "get", "global", name) == "1"
        passed("native TCL flip-answer Global off/on readback, unsupported identity, denied write")
    finally:
        if original == "null":
            shell("settings", "delete", "global", name)
        else:
            shell("settings", "put", "global", name, original)


def flat_dial_field():
    # Force system light/dark, leaving the app's default Follow system policy intact.
    # Only dial previews are used here; no call or SMS is submitted.
    original = shell("settings", "get", "secure", "ui_night_mode")
    try:
        for night, page, accent in (
            ("no", (226,236,247), (27,87,176)),
            ("yes", (11,14,19), (61,139,255)),
        ):
            shell("cmd", "uimode", "night", night)
            shell("am", "force-stop", PACKAGE)
            for label, typed in (("fits", "202555019312"), ("overflow", "2025550193123456789012")):
                start("-a", "android.intent.action.DIAL", "-d", "tel:" + typed, "-p", PACKAGE)
                ui = wait_until("flat number preview " + label, lambda nodes: number_field(nodes) and
                                digits(number_field(nodes)[0].get("text", "")) == typed)
                field = number_field(ui)[0]
                left, top, right, bottom = bounds(field)
                assert left <= 8 and right >= 232, (left, right, field)
                assert not resource(ui, "dialpad_number_icon") and not resource(ui, "dialpad_number_row")
                # The field must accept actual raw navigation and use the line, not a focus box.
                if field.get("focused") != "true":
                    key("DPAD_UP")
                    ui = wait_until("number explicitly focused", lambda nodes:
                                    number_field(nodes) and number_field(nodes)[0].get("focused") == "true")
                shot("dialfield-" + night + "-" + label)
                raw = subprocess.check_output(("adb", "exec-out", "screencap"), timeout=25)
                width, height = struct.unpack("<II", raw[:8])
                assert (width, height) == (240, 320)
                rgba = raw[len(raw)-4*width*height:]
                def pixel(x,y):
                    offset = 4*(y*width+x)
                    return tuple(rgba[offset:offset+3])
                # Read the untouched right/left field edges and the line below.
                # The field edge is flat page color even while focused.
                assert pixel(left, top+2) == page and pixel(right-1, top+2) == page, (night, left, top, pixel(left,top+2), pixel(right-1,top+2))
                assert any(pixel(120,y) == accent for y in range(bottom, min(bottom+5,height))), (night, bottom)
                print("Flat field", night, label, "bounds", (left,top,right,bottom), "full digits", len(typed), flush=True)
                shell("am", "force-stop", PACKAGE)
        passed("full-width number and accent underline in both system themes, full data retained on overflow")
    finally:
        shell("cmd", "uimode", "night", {"1":"no", "2":"yes"}.get(original, "auto"))
        shell("am", "force-stop", PACKAGE)


def main():
    install()
    if BUILD == "old":
        old_failure()
        return
    failed = []
    # each part is tried even if an earlier one failed, so one run shows everything
    group = os.environ.get("SHOMER_FEATURES_GROUP", "all")
    if group == "fake-line":
        assert BUILD == "debug"
        parts = (hold_not_reported,)
    elif group == "standard":
        parts = (flat_dial_field, picker, speed_dial, hold) + ((native_flip_answer_setting,) if BUILD == "debug" else ())
    elif group == "all":
        parts = (flat_dial_field, picker, speed_dial, hold) + ((hold_not_reported, native_flip_answer_setting) if BUILD == "debug" else ())
    else:
        raise AssertionError(f"Unknown Phone features group: {group}")
    for part in parts:
        try:
            part()
        except Exception:
            traceback.print_exc()
            shot(f"failed-{part.__name__}")
            failed.append(part.__name__)
            end_calls()
            shell("am", "force-stop", PACKAGE)
            wait_for_default_dialer()
    assert not failed, f"Failed on the {BUILD} build: {failed}"


if __name__ == "__main__":
    main()

"""Actual Android ENVELOPE/APP_EMAIL trampoline; exact shared Phone APK +
re-signed TEST COPY of released Messages. Wiped offline Android 11 only.
All contacts and recipient addresses are synthetic. Never press Send or
commit a valid outgoing call; no real SMS, call, private data, or production keys.
"""
import re
import subprocess
import time
import xml.etree.ElementTree as ET

import android_smoke as phone

MSG = "com.shomer.messages"
RAW = "content://com.android.contacts/raw_contacts"
DATA = "content://com.android.contacts/data"
assert phone.PACKAGE == "com.shomer.phone"


def nodes():
    phone.shell("rm", "-f", phone.DUMP_PATH)
    if "dumped to" not in phone.dump_screen():
        raise AssertionError("screen unavailable")
    return ET.fromstring(phone.adb("exec-out", "cat", phone.DUMP_PATH))


def wait(what, condition, seconds=35):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        try:
            if condition():
                print("PASS", what, flush=True)
                return
        except (ET.ParseError, subprocess.SubprocessError, AssertionError):
            pass
        time.sleep(0.25)
    print("Top activity:", [x.strip() for x in phone.shell("dumpsys", "activity", "activities").splitlines()
                            if "topResumedActivity" in x or "mResumedActivity" in x], flush=True)
    try:
        print([(n.get("package"), n.get("resource-id"), n.get("class"), n.get("text"),
                n.get("focusable"), n.get("focused"), n.get("selected"), n.get("bounds"))
               for n in nodes().iter("node")], flush=True)
    except Exception:
        pass
    raise AssertionError(what)


def raw_ids():
    return {int(re.search(r"_id=(\d+)", row).group(1)) for row in
            phone.rows(phone.content("query", "--uri", RAW, "--projection", "_id"))}


def seed(label, *numbers):
    before = raw_ids()
    phone.content("insert", "--uri", RAW, "--bind", "aggregation_mode:i:0")
    created = raw_ids() - before
    assert len(created) == 1, created
    raw = created.pop()
    phone.content("insert", "--uri", DATA, "--bind", "raw_contact_id:i:" + str(raw),
                  "--bind", "mimetype:s:vnd.android.cursor.item/name", "--bind", "data1:s:" + phone.quoted(label))
    for i, number in enumerate(numbers):
        phone.content("insert", "--uri", DATA, "--bind", "raw_contact_id:i:" + str(raw),
                      "--bind", "mimetype:s:vnd.android.cursor.item/phone_v2",
                      "--bind", "data1:s:" + number, "--bind", "data2:i:" + str(2 + i))
    wait("fixture has live positive aggregate", lambda: any(
        re.search(r"contact_id=[1-9]\d*", row) and "deleted=0" in row
        for row in phone.rows(phone.content("query", "--uri", RAW, "--projection", "contact_id:deleted",
                                            "--where", phone.quoted(f"_id={raw}")))))
    return raw


def focused_label(label):
    for node in nodes().iter("node"):
        if (node.get("package") == phone.PACKAGE and node.get("focused") == "true" and
                node.get("resource-id", "").endswith(":id/item_contact_frame") and any(
                    child.get("resource-id", "").endswith(":id/item_contact_name") and child.get("text") == label
                    for child in node.iter("node"))):
            return True
    return False


def input_focused(typed):
    return any(n.get("package") == phone.PACKAGE and n.get("resource-id", "").endswith(":id/dialpad_number") and
               n.get("focused") == "true" and phone.digits(n.get("text", "")) == typed
               for n in nodes().iter("node"))


def focus_evidence(why):
    root = nodes()
    print("Focus evidence", why, [
        (n.get("resource-id"), n.get("class"), n.get("text"), n.get("focusable"),
         n.get("focused"), n.get("selected"), n.get("bounds"))
        for n in root.iter("node") if n.get("package") == phone.PACKAGE
    ], flush=True)
    print("Window focus", [line.strip() for line in phone.shell("dumpsys", "window").splitlines()
                           if any(x in line for x in ("mCurrentFocus", "mFocusedApp", "mInTouchMode"))], flush=True)


def physical_key(name):
    print("KEYCODE_" + name, flush=True)
    phone.key(name)


def selected_key(label, name):
    focus_evidence("immediately before exact selected hardware action")
    assert focused_label(label), "Exact selected row lost before hardware action; refusing raw fallback"
    physical_key(name)


def typed_key(typed, name):
    focus_evidence("immediately before exact raw hardware action")
    assert input_focused(typed), "Exact typed field lost before raw hardware action"
    physical_key(name)


def open_dial(typed, label=None, selected=True):
    # Start Phone itself, then navigate with actual physical digits. A direct
    # shell ACTION_DIAL launch left the emulator outside real keypad focus.
    phone.shell("am", "force-stop", phone.PACKAGE)
    phone.launcher()
    phone.wait_until("Phone Main ready for genuine physical digit", lambda ui:
                     bool(phone.resource(ui, "main_dialpad")))
    # Exit emulator touch mode through actual D-pad navigation before digit
    # injection, as a user operates the real hardware keypad.
    physical_key("DPAD_UP")
    focus_evidence("Main after physical navigation, before first digit")
    physical_key(typed[0])
    phone.wait_until("first digit reached Dialpad before remaining physical keys", lambda ui:
                     phone.has_number(ui, typed[0]))
    for digit in typed[1:]:
        physical_key(digit)
    phone.wait_until("exact typed query and actual requested row label", lambda ui:
                     phone.has_number(ui, typed) and (label is None or any(
                         n.get("text") == label for n in phone.resource(ui, "item_contact_name"))))
    focus_evidence("after real keypad typing")
    wait("actual typed field focus after physical Main entry/digits", lambda: input_focused(typed))
    if selected:
        assert label is not None
        for _ in range(4):
            if focused_label(label):
                break
            assert input_focused(typed), "Raw field not focused before DOWN; no action key sent"
            physical_key("DPAD_DOWN")
            time.sleep(.35)
            focus_evidence("after physical DOWN to selected contact")
        wait("exact contact row focused before hardware key", lambda: focused_label(label))


def addresses():
    result = phone.shell("sqlite3", "/data/user/0/com.shomer.messages/databases/dsms.db",
                         phone.quoted("SELECT addresses FROM conversations"))
    return {phone.digits(x) for x in result.splitlines() if x.strip()}


def has_address(values, number):
    return any(v == number or v.endswith(number) for v in values)


def thread_open(label, target, excluded=()):
    def exact():
        top = phone.shell("dumpsys", "activity", "activities")
        if not any(MSG + "/" in line and "ThreadActivity" in line for line in top.splitlines()
                   if "mResumedActivity" in line or "topResumedActivity" in line):
            return False
        ui = [n for n in nodes().iter("node") if n.get("package") == MSG]
        title = [n.get("text", "") for n in ui if n.get("resource-id", "").endswith(":id/threadTitle")]
        compose = [n for n in ui if n.get("resource-id", "").endswith(":id/composeInput")]
        if not title or not compose or not any(n.get("focused") == "true" for n in compose):
            return False
        if not any(label in value or phone.digits(value).endswith(target) for value in title):
            return False
        actual = addresses()
        return has_address(actual, target) and all(not has_address(actual, x) for x in excluded)
    wait("Messages exact conversation address " + target, exact)


def chooser(numbers):
    def shown():
        texts = [phone.digits(n.get("text", "")) for n in nodes().iter("node") if n.get("package") == phone.PACKAGE]
        return all(any(t.endswith(number) for t in texts) for number in numbers)
    wait("both original exact destinations in number chooser", shown)


def choose_number(number):
    for _ in range(4):
        if any(n.get("focused") == "true" and phone.digits(n.get("text", "")).endswith(number)
               for n in nodes().iter("node") if n.get("package") == phone.PACKAGE):
            phone.key("DPAD_CENTER")
            return
        phone.key("DPAD_DOWN")
    raise AssertionError("did not focus exact requested chooser number")


def resumed_task():
    """The task is part of this handoff's actual Android ownership."""
    resumed = phone.resumed_activity()
    match = re.search(r"\bt(\d+)\}", resumed)
    assert match, resumed
    return resumed, int(match.group(1))


def keypad_task():
    resumed, task = resumed_task()
    assert phone.PACKAGE + "/" in resumed and "DialpadActivity" in resumed, resumed
    return task


def leave_successful_thread(origin_task):
    # Pinned released Messages 0.2.2 opens recipient-only ThreadActivity
    # within its caller's task when Phone deliberately omits NEW_TASK.
    # Its explicit toolbar Back finishes the thread (not its task) and
    # returns to the keypad. Physical Back while the empty composer owns
    # focus belongs to text/IME, and its empty message list cannot navigate
    # into the header; this pinned older companion is not the subject of the
    # Phone key tests. Use its real visible Back control for fixture cleanup.
    # Force-stopping Phone with that foreign activity still on top leaves an
    # orphaned Phone-affinity task foreground; the launcher alias then brings
    # that existing foreign top forward. Exit normally BEFORE resetting Phone
    # for the next test, and assert the real return and cleared draft.
    resumed, task = resumed_task()
    assert MSG + "/" in resumed and "ThreadActivity" in resumed and task == origin_task, (
        "Pinned Messages thread did not preserve the Phone origin task", resumed, origin_task)
    before = addresses()
    # No new text, Send, database change, or task manipulation. The hardware
    # Envelope and chooser assertions already passed before this cleanup;
    # tap only the verified visible on-screen Back button in the wiped emulator.
    back = [node.attrib for node in nodes().iter("node")
            if node.get("package") == MSG and node.get("resource-id") == MSG + ":id/btnBack"
            and node.get("enabled") == "true" and node.get("clickable") == "true"]
    assert len(back) == 1 and phone.bounds(back[0]), ("Expected exact Messages toolbar Back", back)
    left, top, right, bottom = phone.bounds(back[0])
    assert left < right and top < bottom, back
    print("Fixture cleanup: click verified Messages toolbar Back", flush=True)
    phone.shell("input", "tap", str((left + right) // 2), str((top + bottom) // 2))
    def exact_return():
        resumed, task = resumed_task()
        return phone.PACKAGE + "/" in resumed and "DialpadActivity" in resumed and task == origin_task and any(
            n.get("package") == phone.PACKAGE and
            n.get("resource-id", "").endswith(":id/dialpad_number") and
            not phone.digits(n.get("text", "")) for n in nodes().iter("node"))
    wait("Toolbar Back from exact Messages thread restores its own cleared Phone keypad", exact_return)
    assert addresses() == before, "Toolbar Back unexpectedly changed conversation addresses"


def no_thread_or_new_addresses(before, seconds=3):
    until = time.monotonic() + seconds
    while time.monotonic() < until:
        resumed = [x for x in phone.shell("dumpsys", "activity", "activities").splitlines()
                   if "mResumedActivity" in x or "topResumedActivity" in x]
        assert not any(MSG + "/" in x and "ThreadActivity" in x for x in resumed), resumed
        assert addresses() == before, "unexpected new conversation"
        time.sleep(.35)


def test():
    phone.assert_installed()
    assert phone.shell("pm", "path", MSG).startswith("package:")
    # Real Android's APP_EMAIL destination is the published Messages trampoline.
    query = phone.shell("cmd", "package", "query-activities", "--brief", "-a", "android.intent.action.MAIN",
                        "-c", "android.intent.category.APP_EMAIL")
    assert MSG in query and "MessageKeyActivity" in query, query
    # Emulator-only role assignment avoids the first-run default dialer prompt
    # during the real Main→physical digit entry; never place a call.
    phone.shell("cmd", "role", "add-role-holder", "android.app.role.DIALER", phone.PACKAGE)
    phone.start("-n", MSG + "/.ui.MainActivity")
    time.sleep(2)
    phone.shell("am", "force-stop", MSG)  # the first physical key exercises cold trampoline admission
    single = "2025550121"
    multi = ("2025550122", "2025550123")
    stale = ("2025550124", "2025550125")
    vanished = "2025550126"
    seed("Jade Key", single)
    seed("Milo Key", *multi)
    stale_raw = seed("Zora Key", *stale)
    gone_raw = seed("Vera Key", vanished)

    open_dial("5233", "Jade Key")
    origin_task = keypad_task()
    before_handoff = phone.handoff_event_marker()
    selected_key("Jade Key", "ENVELOPE")
    thread_open("Jade Key", single, excluded=("5233",))
    phone.assert_no_home_resume(before_handoff, "ThreadActivity", "selected keypad row to Messages")
    leave_successful_thread(origin_task)

    # Explicit raw entry remains raw even after a contact-owned handoff.
    raw = "2025550193"
    open_dial(raw, selected=False)
    origin_task = keypad_task()
    before_handoff = phone.handoff_event_marker()
    typed_key(raw, "ENVELOPE")
    thread_open(raw, raw)
    phone.assert_no_home_resume(before_handoff, "ThreadActivity", "typed keypad number to Messages")
    leave_successful_thread(origin_task)

    open_dial("6456", "Milo Key")
    selected_key("Milo Key", "CALL")  # multi-number chooser; never confirm a call
    chooser(multi)
    physical_key("BACK")
    wait("green-key cancellation retained exact focused T9 row", lambda: focused_label("Milo Key"))
    phone.wait_until("green key leaves original query untouched", lambda ui: phone.has_number(ui, "6456"))

    # Inject physical Call DOWN, explicit navigation, then matching Call UP.
    before = addresses()
    result = phone.shell("CLASSPATH=/data/local/tmp/shomerdump.jar:/system/framework/uiautomator.jar "
                         "app_process /system/bin ShomerDump --cancel-call-sequence")
    assert "canceled call sequence injected" in result, result
    wait("stale green key release did not open chooser or call", lambda: input_focused("6456"))
    no_thread_or_new_addresses(before)
    assert not re.search(r"mCallState=[12]\b", phone.shell("dumpsys", "telephony.registry"))
    physical_key("DPAD_DOWN")
    wait("reselected exact row after canceled key gesture", lambda: focused_label("Milo Key"))

    selected_key("Milo Key", "ENVELOPE")
    chooser(multi)
    physical_key("BACK")
    wait("Messages-key cancellation retained exact focused T9 row", lambda: focused_label("Milo Key"))
    phone.wait_until("Messages key leaves original query untouched", lambda ui: phone.has_number(ui, "6456"))
    origin_task = keypad_task()
    selected_key("Milo Key", "ENVELOPE")
    chooser(multi)
    choose_number(multi[1])
    thread_open("Milo Key", multi[1], excluded=(multi[0], "6456"))
    leave_successful_thread(origin_task)

    open_dial("9672", "Zora Key")
    selected_key("Zora Key", "ENVELOPE")
    chooser(stale)
    before = addresses()
    phone.content("delete", "--uri", DATA, "--where", phone.quoted(
        f"raw_contact_id={stale_raw} AND data1='{stale[1]}'"))
    time.sleep(0.7)
    # A live observer may proactively dismiss the invalidated chooser;
    # otherwise choose its old exact displayed number and verify the commit
    # fence refuses it. Never press OK on the typed query after auto dismissal.
    if any(phone.digits(n.get("text", "")).endswith(stale[1]) and n.get("package") == phone.PACKAGE
           for n in nodes().iter("node")):
        choose_number(stale[1])
    no_thread_or_new_addresses(before)

    open_dial("8372", "Vera Key")
    before = addresses()
    phone.content("delete", "--uri", RAW + "/" + str(gone_raw))
    phone.wait_until("obsolete selected row removed", lambda ui:
        phone.has_number(ui, "8372") and not any(n.get("text") == "Vera Key" for n in ui))
    physical_key("ENVELOPE")
    no_thread_or_new_addresses(before)
    # A real stopped screen clears the old draft/selection (privacy behavior unchanged).
    physical_key("HOME")
    open_dial("2025550194", selected=False)
    assert not any(n.get("text") == "Vera Key" for n in nodes().iter("node"))
    print("Actual signature-protected hardware message key, focus and stale selection regression passed.", flush=True)


if __name__ == "__main__":
    test()

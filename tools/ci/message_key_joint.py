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
        print([(n.get("package"), n.get("resource-id"), n.get("text"), n.get("focused"))
               for n in nodes().iter("node") if n.get("text")], flush=True)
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
        if node.get("package") == phone.PACKAGE and node.get("focused") == "true" and any(
                child.get("text") == label for child in node.iter("node")):
            return True
    return False


def input_focused(typed):
    return any(n.get("package") == phone.PACKAGE and n.get("resource-id", "").endswith(":id/dialpad_number") and
               n.get("focused") == "true" and phone.digits(n.get("text", "")) == typed
               for n in nodes().iter("node"))


def open_dial(typed, label=None, selected=True):
    phone.start("-f", "0x10008000", "-a", "android.intent.action.DIAL", "-d", "tel:" + typed, "-p", phone.PACKAGE)
    phone.wait_until("exact typed query and requested suggestion", lambda ui:
        phone.has_number(ui, typed) and (label is None or any(n.get("text") == label for n in ui)))
    wait("actual typed field focus", lambda: input_focused(typed))
    if selected:
        assert label is not None
        for _ in range(4):
            if focused_label(label):
                break
            if input_focused(typed):
                phone.key("DPAD_DOWN")
            time.sleep(.25)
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
    phone.key("ENVELOPE")
    thread_open("Jade Key", single, excluded=("5233",))

    # Explicit raw entry remains raw even after a contact-owned handoff.
    raw = "2025550193"
    open_dial(raw, selected=False)
    phone.key("ENVELOPE")
    thread_open(raw, raw)

    open_dial("6456", "Milo Key")
    phone.key("CALL")  # multi-number chooser; never confirm a call
    chooser(multi)
    phone.key("BACK")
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
    phone.key("DPAD_DOWN")
    wait("reselected exact row after canceled key gesture", lambda: focused_label("Milo Key"))

    phone.key("ENVELOPE")
    chooser(multi)
    phone.key("BACK")
    wait("Messages-key cancellation retained exact focused T9 row", lambda: focused_label("Milo Key"))
    phone.wait_until("Messages key leaves original query untouched", lambda ui: phone.has_number(ui, "6456"))
    phone.key("ENVELOPE")
    chooser(multi)
    choose_number(multi[1])
    thread_open("Milo Key", multi[1], excluded=(multi[0], "6456"))

    open_dial("9672", "Zora Key")
    phone.key("ENVELOPE")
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
    phone.key("ENVELOPE")
    no_thread_or_new_addresses(before)
    # A real stopped screen clears the old draft/selection (privacy behavior unchanged).
    phone.key("HOME")
    open_dial("2025550194", selected=False)
    assert not any(n.get("text") == "Vera Key" for n in nodes().iter("node"))
    print("Actual signature-protected hardware message key, focus and stale selection regression passed.", flush=True)


if __name__ == "__main__":
    test()

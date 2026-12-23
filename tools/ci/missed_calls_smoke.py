"""Missed calls over restarts of the CI emulator: seen ones stay away, unseen ones come back.

True missed calls come from the emulator's modem (gsm call, then gsm cancel). Private ones, and a call that is logged
without its broadcast, are written to the call log as root; Telecom reads that log itself at every start.
"""
import re
import subprocess
import time
import traceback
import xml.etree.ElementTree as ET

from android_smoke import (CALL_ACTIVITY, DUMP_PATH, PACKAGE, adb, bounds, dump_screen, has_number, key, launcher,
                           quoted, resource, rows, settle_home, shell, wait_for_call_screen, wait_for_default_dialer,
                           wait_until)

UNSEEN = "type=3 AND new=1 AND is_read=0"
CALLS = "content://call_log/calls"


def root_content(*args):
    return shell("su", "0", "content", *args)


def unseen():
    """What Telecom shows again at the next start."""
    return [int(re.search(r"_id=(\d+)", row).group(1)) for row in rows(
        root_content("query", "--uri", CALLS, "--projection", "_id", "--where", quoted(UNSEEN)))]


def card():
    """The title of Phone's missed-call notification that is showing, or None."""
    records = shell("dumpsys", "notification", "--noredact").split("NotificationRecord(")[1:]
    for record in records:
        if f"pkg={PACKAGE} " in record and " id=43 " in record:
            return re.search(r"android\.title=\w+ \((.*)\)", record).group(1)
    return None


def expect(what, read, wanted, seconds=30):
    deadline = time.monotonic() + seconds
    while (seen := read()) != wanted:
        assert time.monotonic() < deadline, f"{what}: expected {wanted!r}, got {seen!r}; unseen rows {unseen()}"
        time.sleep(1)
    print(f"  {what}: {seen!r}", flush=True)


def miss(number):
    before = len(unseen())
    adb("emu", "gsm", "call", number)
    wait_for_call_screen("the ringing screen for " + number)
    time.sleep(1)
    adb("emu", "gsm", "cancel", number)
    expect(f"unseen calls after missing {number}", lambda: len(unseen()), before + 1)
    time.sleep(4)


def log_missed(number, presentation):
    root_content("insert", "--uri", CALLS, "--bind", "number:s:" + number, "--bind", f"presentation:i:{presentation}",
                 "--bind", f"date:l:{int(shell('date', '+%s')) * 1000}", "--bind", "type:i:3", "--bind", "duration:i:0",
                 "--bind", "new:i:1", "--bind", "is_read:i:0")


def reboot():
    boot = shell("cat", "/proc/sys/kernel/random/boot_id")
    adb("reboot")
    deadline = time.monotonic() + 240
    while True:
        assert time.monotonic() < deadline, "The emulator did not start again"
        time.sleep(3)
        try:
            if shell("cat", "/proc/sys/kernel/random/boot_id") != boot and shell("getprop", "sys.boot_completed") == "1":
                break
        except subprocess.SubprocessError:
            pass
    key("WAKEUP")
    shell("wm", "dismiss-keyguard")
    wait_for_default_dialer(60)
    print("  restarted", flush=True)


def stays_away(what, seconds=40):
    # A call that does come back shows within this time (see the restarts with an unseen call).
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        seen = card()
        assert seen is None, f"{what}: the notification {seen!r} is back; unseen rows {unseen()}"
        time.sleep(2)
    print(f"  {what}: no notification", flush=True)


def kill_phone():
    """As when Android needs the memory; unlike a force-stop this leaves the notification."""
    pid = shell("pidof", PACKAGE)
    shell("su", "0", "kill", "-9", *pid.split())
    time.sleep(2)
    assert card() is not None, "Killing the process took the notification away"


def shade(find, what):
    """Open the notification shade and return the middle of the node that find picks."""
    shell("cmd", "statusbar", "expand-notifications")
    deadline = time.monotonic() + 30
    scrolls = 0
    while time.monotonic() < deadline:
        time.sleep(1.5)
        shell("rm", "-f", DUMP_PATH)
        if "dumped to" not in dump_screen():
            continue
        nodes = [node.attrib for node in ET.fromstring(adb("exec-out", "cat", DUMP_PATH)).iter("node")]
        for node in nodes:
            if find(node) and bounds(node):
                left, top, right, bottom = bounds(node)
                if bottom > top and right > left:
                    return (left + right) // 2, (top + bottom) // 2
        if scrolls < 4:
            scrolls += 1
            shell("input", "swipe", "120", "250", "120", "120", "300")
    print("shade:", [(n.get("resource-id"), n.get("text"), n.get("bounds")) for n in nodes if n.get("text")])
    raise AssertionError(f"No {what} in the notification shade")


def on_card(node):
    return bool(re.fullmatch(r"Missed call|\d+ missed calls", node.get("text", "")))


def swipe_card():
    _, y = shade(on_card, "missed-call card")
    shell("input", "swipe", "40", str(y), "235", str(y), "150")
    time.sleep(3)
    shell("cmd", "statusbar", "collapse")


def clear_all():
    x, y = shade(lambda node: node.get("text", "").lower() == "clear all", "Clear all")
    shell("input", "tap", str(x), str(y))
    time.sleep(3)
    shell("cmd", "statusbar", "collapse")


def tap_card():
    x, y = shade(on_card, "missed-call card")
    shell("input", "tap", str(x), str(y))


def history_open():
    wait_until("the call history", lambda ui: resource(ui, "recents_list"))


def fresh():
    """No unseen call and no card, with Phone started once (a stopped app gets no broadcast)."""
    shell("cmd", "statusbar", "collapse")
    root_content("update", "--uri", CALLS, "--bind", "new:i:0", "--bind", "is_read:i:1", "--where", quoted("type=3"))
    shell("am", "force-stop", PACKAGE)
    launcher()
    history_open()
    settle_home()
    assert not unseen() and card() is None


def several_dismissed_then_a_new_call():
    for number in ("5550201", "5550202", "5550203"):
        miss(number)
        settle_home()
    expect("notification", card, "3 missed calls")
    swipe_card()
    expect("notification after swiping it away", card, None)
    reboot()
    stays_away("after the restart")
    miss("5550204")
    expect("notification for the next missed call", card, "Missed call")


def next_call_counts_from_one_without_a_restart():
    miss("5550211")
    settle_home()
    miss("5550212")
    settle_home()
    expect("notification", card, "2 missed calls")
    swipe_card()
    expect("notification after swiping it away", card, None)
    miss("5550213")
    settle_home()
    expect("notification for the next missed call", card, "Missed call")
    # Not dismissed: it returns, and twice.
    for _ in range(2):
        reboot()
        expect("notification after the restart", card, "Missed call", 60)


def newer_call_and_dead_process():
    miss("5550221")
    settle_home()
    expect("notification", card, "Missed call")
    first = unseen()
    log_missed("5550222", 1)  # logged, but its broadcast has not come
    kill_phone()
    swipe_card()
    expect("the older call is seen, the newer is not", lambda: len(unseen()), 1)
    assert unseen() != first
    expect("notification for the newer call", card, "Missed call")
    log_missed("", 2)
    reboot()
    expect("notification after the restart", card, "2 missed calls", 60)
    kill_phone()
    clear_all()
    expect("notification after Clear all", card, None)
    reboot()
    stays_away("after the restart")
    reboot()
    stays_away("after one more restart")


def history_opened_in_the_app():
    miss("5550231")
    settle_home()
    miss("5550232")
    settle_home()
    expect("notification", card, "2 missed calls")
    launcher()
    history_open()
    expect("notification after opening the call history", card, None)
    settle_home()
    reboot()
    stays_away("after the restart")


def private_calls_and_opening_the_card():
    log_missed("", 2)
    log_missed("", 2)
    reboot()
    expect("notification after the restart", card, "2 missed calls", 60)
    tap_card()
    history_open()
    expect("notification after opening it", card, None)
    settle_home()
    reboot()
    stays_away("after the restart")


def history_left_open_is_not_seen():
    launcher()
    history_open()
    miss("5550241")  # nobody presses a key
    assert CALL_ACTIVITY not in shell("dumpsys", "activity", "activities").split("ResumedActivity")[1][:200]
    time.sleep(6)
    expect("notification with the history left open", card, "Missed call")
    reboot()
    expect("notification after the restart", card, "Missed call", 60)
    x, y = shade(lambda node: node.get("text", "").lower() == "call back", "Call back")
    shell("input", "tap", str(x), str(y))
    wait_until("the number in the dialpad", lambda ui: has_number(ui, "5550241"))
    expect("notification after Call back", card, None)
    settle_home()
    reboot()
    stays_away("after the restart")


def main():
    failed = []
    for scenario in (several_dismissed_then_a_new_call, next_call_counts_from_one_without_a_restart,
                     newer_call_and_dead_process, history_opened_in_the_app, private_calls_and_opening_the_card,
                     history_left_open_is_not_seen):
        name = scenario.__name__.replace("_", " ")
        print("CHECK: missed calls,", name, flush=True)
        try:
            fresh()
            scenario()
            print("PASS: missed calls,", name, flush=True)
        except Exception as error:
            failed.append(name)
            traceback.print_exc()
            print(f"FAIL: missed calls, {name}: {error}", flush=True)
    assert not failed, failed


if __name__ == "__main__":
    main()

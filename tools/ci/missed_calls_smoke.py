"""Missed calls over restarts of the CI emulator: seen ones stay away, unseen ones come back.

True missed calls come from the emulator's modem (gsm call, then gsm cancel). Private ones, and a call that is logged
without its broadcast, are written to the call log as root; Telecom reads that log itself at every start.
"""
import re
import subprocess
import time
import traceback

from android_smoke import (CALL_ACTIVITY, PACKAGE, adb, has_number, key, launcher, quoted, resource, rows,
                           settle_home, shell, wait_for_call_screen, wait_for_default_dialer, wait_until)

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


def shade(wanted, what):
    """Open the notification shade and return the middle of the first text there that matches, and the screen's width
    (the emulator starts again at its own size, whatever "wm size" was)."""
    seen = []
    for attempt in range(10):
        if attempt % 3 == 0:
            shell("cmd", "statusbar", "expand-notifications")
        time.sleep(1.5)
        output = shell("CLASSPATH=/data/local/tmp/shomerdump.jar:/system/framework/uiautomator.jar "
                       "app_process /system/bin ShomerDump - 240 320 all 2>&1")
        seen = [line.split("\t") for line in output.splitlines() if line.startswith("text\tcom.android.systemui\t")]
        width, height = (max((int(line[at]) for line in seen), default=0) for at in (4, 5))
        for _, _, left, top, right, bottom, text in seen:
            if re.fullmatch(wanted, text, re.IGNORECASE) and int(bottom) > int(top) and int(right) > int(left):
                return (int(left) + int(right)) // 2, (int(top) + int(bottom)) // 2, width
        if attempt >= 2:
            shell("input", "swipe", str(width // 2), str(height * 3 // 4), str(width // 2), str(height // 2), "300")
    raise AssertionError(f"No {what} in the notification shade: {seen or output[-1500:]}")


CARD = r"Missed call|\d+ missed calls"


def swipe_card():
    _, y, width = shade(CARD, "missed-call card")
    shell("input", "swipe", str(width // 6), str(y), str(width - 5), str(y), "200")
    time.sleep(3)
    shell("cmd", "statusbar", "collapse")


def clear_all():
    x, y, _ = shade("Clear all", "Clear all")
    shell("input", "tap", str(x), str(y))
    time.sleep(3)
    shell("cmd", "statusbar", "collapse")


def tap_card():
    x, y, _ = shade(CARD, "missed-call card")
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
    x, y, _ = shade("Call back", "Call back")
    shell("input", "tap", str(x), str(y))
    wait_until("the number in the dialpad", lambda ui: has_number(ui, "5550241"))
    expect("notification after Call back", card, None)
    settle_home()
    reboot()
    stays_away("after the restart")


def main():
    # An empty history shows no list.
    root_content("insert", "--uri", CALLS, "--bind", "number:s:5550200", "--bind", "date:l:1000", "--bind", "type:i:1",
                 "--bind", "duration:i:30", "--bind", "presentation:i:1", "--bind", "new:i:0")
    # The notification shade does not open after "wm size" and "wm density" until the next start.
    reboot()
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

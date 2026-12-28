"""Missed calls over restarts of the CI emulator: seen ones stay away, unseen ones come back.

True missed calls come from the emulator's modem (gsm call, then gsm cancel). Private ones, and a call that is logged
without its broadcast, are written to the call log as root; Telecom reads that log itself at every start.
"""
import os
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


def flip_screen():
    """The emulator starts at its own size again. The notification shade only works at the size it was started with,
    so SystemUI starts again too; the notifications stay as they are."""
    shell("wm", "size", "240x320")
    shell("wm", "density", "120")
    time.sleep(2)
    before = shell("pidof", "com.android.systemui")
    shell("su", "0", "kill", "-9", *before.split())
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        time.sleep(2)
        now = subprocess.run(("adb", "shell", "pidof com.android.systemui"), text=True, timeout=25,
                             stdout=subprocess.PIPE).stdout.strip()
        if now and now != before and any(line[6] == "Back" for line in shade_texts()):
            return
    raise AssertionError("SystemUI did not start again")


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
    flip_screen()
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


def shade_texts():
    output = subprocess.run(
        ("adb", "shell", "CLASSPATH=/data/local/tmp/shomerdump.jar:/system/framework/uiautomator.jar "
         "app_process /system/bin ShomerDump - 240 320 all 2>&1"), text=True, timeout=25, stdout=subprocess.PIPE).stdout
    return [line.split("\t") for line in output.splitlines() if line.startswith("text\tcom.android.systemui\t")]


def look(what):
    """Keep what is on the screen, so that one run tells what happened."""
    look.count = getattr(look, "count", 0) + 1
    name = f"{look.count:02d}-{re.sub('[^a-z0-9]+', '-', what.lower())}"
    folder = os.path.join(os.environ.get("RUNNER_TEMP", "/tmp"), "missed-calls")
    os.makedirs(folder, exist_ok=True)
    with open(os.path.join(folder, name + ".png"), "wb") as picture:
        picture.write(subprocess.check_output(("adb", "exec-out", "screencap", "-p"), timeout=25))
    with open(os.path.join(folder, name + ".txt"), "w") as text:
        text.write("\n".join(map("\t".join, shade_texts())) + "\n\n" + shell("dumpsys", "notification", "--noredact"))
    print(f"  look {name}: card {card()!r}, unseen rows {unseen()}", flush=True)


CARD = r"Missed call|\d+ missed calls"
SHADE = r"\w{3}, \w{3} \d+"  # the date at the top of the open shade


def shade(wanted, what):
    """Open the notification shade and return the middle of the first text there that matches, once it stands still."""
    shell("cmd", "statusbar", "collapse")  # so that it opens at its top
    time.sleep(1.5)
    last = None
    for _ in range(16):
        texts = shade_texts()
        found = [tuple(map(int, line[2:6])) for line in texts if re.fullmatch(wanted, line[6], re.IGNORECASE)]
        # Icons of notifications further down cover the lowest line of the list, but not its end (Clear all).
        lowest = 270 if what == "Clear all" else 238
        found = [at for at in found if at[2] > at[0] and at[3] > at[1] and at[3] <= lowest]
        if found and found[0] == last:
            return (last[0] + last[2]) // 2, (last[1] + last[3]) // 2
        last = found[0] if found else None
        if not found:
            if any(re.fullmatch(SHADE, line[6], re.IGNORECASE) for line in texts):
                shell("input", "swipe", "120", "230", "120", "150", "400")  # further down in the list
            else:
                shell("cmd", "statusbar", "expand-notifications")
        time.sleep(1.5)
    look("no " + what)
    raise AssertionError(f"No {what} in the notification shade: {[line[2:] for line in texts]}")


def swipe():
    _, y = shade(CARD, "missed-call card")
    shell("input", "swipe", "30", str(y), "236", str(y), "120")


def clear_all():
    x, y = shade("Clear all", "Clear all")
    shell("input", "tap", str(x), str(y))


def dismiss(way):
    """As the user does it. The card is gone, or stands for a newer call, when it worked."""
    before = unseen()
    other = swipe if way is clear_all else clear_all
    for act in (way, way, other):
        look("before " + act.__name__)
        try:
            act()
        except AssertionError as error:
            print("  NOTE:", str(error)[:600], flush=True)
        time.sleep(4)
        look("after " + act.__name__)
        if card() is None or unseen() != before:
            print(f"  dismissed with {act.__name__}", flush=True)
            shell("cmd", "statusbar", "collapse")
            return
    raise AssertionError(f"The card could not be dismissed: {card()!r}")


def tap_card():
    x, y = shade(CARD, "missed-call card")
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
    dismiss(clear_all)
    expect("notification after dismissing it", card, None)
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
    dismiss(swipe)
    expect("notification after dismissing it", card, None)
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
    dismiss(swipe)
    expect("the older call is seen, the newer is not", lambda: len(unseen()), 1)
    assert unseen() != first
    expect("notification for the newer call", card, "Missed call")
    log_missed("", 2)
    reboot()
    expect("notification after the restart", card, "2 missed calls", 60)
    kill_phone()
    dismiss(clear_all)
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
    x, y = shade("Call back", "Call back")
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
    groups = {
        "missed-dismiss": (several_dismissed_then_a_new_call, next_call_counts_from_one_without_a_restart),
        "missed-dead-process": (newer_call_and_dead_process,),
        "missed-history": (history_opened_in_the_app, private_calls_and_opening_the_card, history_left_open_is_not_seen),
    }
    group = os.environ.get("SHOMER_MISSED_GROUP")
    scenarios = groups[group] if group else tuple(s for cases in groups.values() for s in cases)
    for scenario in scenarios:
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

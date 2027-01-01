"""Actual keypad flow in debug fake access; no SMS or carrier/network access."""
import sys
import time
from android_smoke import PACKAGE, shell, start, key, shows, wait_until, snapshot, resource
assert shell("getprop", "ro.build.version.sdk") == "30"
assert PACKAGE == "com.shomer.phone.debug"
shell("wm", "size", "240x320")
shell("wm", "density", "160")
fixture = PACKAGE + "/com.shomer.phone.testing.MailboxSetupFixtureActivity"

def select(text):
    for direction in ("DPAD_DOWN", "DPAD_UP", "DPAD_RIGHT", "DPAD_LEFT"):
        for _ in range(8):
            ui = snapshot()
            nodes = [n for n in ui if text in n.get("text", "") and
                     (n.get("focused") == "true" or n.get("selected") == "true")]
            if nodes:
                key("DPAD_CENTER")
                return
            key(direction)
            time.sleep(.12)
    raise AssertionError("Could not focus actual row: " + text)

def open_mode(mode):
    shell("am", "force-stop", PACKAGE)
    start("-n", fixture, "--es", "mode", mode)
    if mode == "disabled":
        wait_until("disabled no operations", lambda ui: shows(ui, "Fixture requests=0 approvals=0 refreshes=0 forgets=0"))
    else:
        wait_until("synthetic SIM selection", lambda ui: shows(ui, "Synthetic SIM"))
        select("Synthetic SIM")

def confirm_cancel():
    ui = wait_until("cancel-focused confirmation", lambda ui: any(
        "Cancel" == n.get("text") and n.get("focused") == "true" for n in ui))
    key("DPAD_CENTER")

def result(requests=0, approvals=0, refreshes=0, forgets=0):
    expected = f"Fixture requests={requests} approvals={approvals} refreshes={refreshes} forgets={forgets}"
    wait_until("exact synthetic action counts", lambda ui: shows(ui, expected))

open_mode("disabled")
open_mode("status")
wait_until("status available", lambda ui: shows(ui, "Check existing carrier mailbox"))
assert not shows(snapshot(), "Download message list")
select("Check existing carrier mailbox")
wait_until("SMS consent shown", lambda ui: shows(ui, "Send one Visual Voicemail status SMS"))
confirm_cancel(); result()
open_mode("status"); select("Check existing carrier mailbox")
wait_until("explicit status consent", lambda ui: shows(ui, "Send one Visual Voicemail status SMS"))
select("Allow"); result(requests=1)
open_mode("denied"); select("Check existing carrier mailbox")
wait_until("explicit status consent", lambda ui: shows(ui, "Send one Visual Voicemail status SMS"))
select("Allow"); result()
open_mode("review")
wait_until("pending review", lambda ui: shows(ui, "Review carrier server"))
assert not shows(snapshot(), "Download message list")
select("Review carrier server")
wait_until("host consent shown", lambda ui: shows(ui, "fixture.imsvm.com"))
confirm_cancel(); result()
open_mode("review"); select("Review carrier server")
wait_until("explicit host consent", lambda ui: shows(ui, "fixture.imsvm.com"))
select("Allow"); result(approvals=1)
open_mode("waiting"); select("Waiting for carrier status"); result()
open_mode("approved"); select("Download message list"); result(refreshes=1)
print("PASS native mailbox eligibility disabled, explicit SMS/host confirm and cancel, approved refresh, zero real carrier operations", flush=True)

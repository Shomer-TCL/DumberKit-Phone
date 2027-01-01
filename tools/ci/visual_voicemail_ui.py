"""240x320 production voicemail UI journey using guarded synthetic fixture only; never carrier traffic."""
import os, time
from pathlib import Path
from android_smoke import PACKAGE, shell, start, key, shows, wait_until, snapshot, adb, resource, bounds

assert PACKAGE == "com.shomer.phone.debug"
assert shell("getprop", "ro.build.version.sdk") == "30"
fixture=PACKAGE+"/com.shomer.phone.testing.VisualVoicemailUiFixtureActivity"
out=Path(os.environ.get("SHOMER_PICTURES",os.path.join(os.environ.get("RUNNER_TEMP","/tmp"),"phone-features","vvm-ui")))
out.mkdir(parents=True,exist_ok=True)
def capture(name):
    import subprocess
    target=out/("vvm-"+name+".png")
    with target.open("wb") as f:
        subprocess.run(["adb","exec-out","screencap","-p"],stdout=f,check=True)
    if name=="delete-confirm": return
    # Actual native hierarchy bounds, not a screenshot title substring hidden behind system bars.
    ui=snapshot()
    title=resource(ui,"vvm_title")
    footer=resource(ui,"vvm_footer")
    assert len(title)==1 and len(footer)==1,(name,title,footer)
    expected="Voicemail" if name in ("playing","paused","dark-player") else "Visual Voicemail"
    assert title[0].get("text")==expected,(name,title)
    l,t,r,b=bounds(title[0])
    fl,ft,fr,fb=bounds(footer[0])
    assert t>=20 and b-t>=20 and ft>b and fb<=288,(name,(l,t,r,b),(fl,ft,fr,fb))
    if name=="review":
        host=resource(ui,"vvm_host")[0];description=resource(ui,"vvm_host_description")[0]
        assert host.get("text")=="fixture.imsvm.com" and description.get("text")=="SIM 1 · TLS encryption"
        assert bounds(host)[3] <= bounds(description)[1] and bounds(description)[3] < ft,(host,description,ft)
    if name=="empty":
        import struct
        raw=subprocess.check_output(["adb","exec-out","screencap"],timeout=25)
        width,height=struct.unpack("<II",raw[:8])
        assert (width,height)==(240,320)
        rgba=raw[-4*width*height:]
        # Untouched page near both edges is light page, not blue focus fill.
        def pixel(x,y):
            offset=4*(y*width+x)
            return tuple(rgba[offset:offset+3])
        for x in (2,237):
            assert pixel(x,ft-5)==(226,236,247),(x,ft,pixel(x,ft-5))
    print("PASS native title/softkey inset and bounds:",name,(l,t,r,b),(fl,ft,fr,fb),flush=True)
def open_mode(mode):
    shell("am","force-stop",PACKAGE)
    start("-n",fixture,"--es","mode",mode)
def wait(text,seconds=30):
    return wait_until(text,lambda ui:shows(ui,text),seconds=seconds)
def focus_text(label):
    for _ in range(14):
        nodes=snapshot()
        if any(x.get("focused")=="true" and label in (x.get("text","")+x.get("content-desc","")) for x in nodes):
            return
        key("DPAD_DOWN")
    raise AssertionError("Unable to focus "+label)
def press_menu(label):
    key("SOFT_LEFT");wait(label);focus_text(label);key("DPAD_CENTER")

open_mode("inbox")
wait("2 unheard");wait("5550101");capture("inbox")
key("DPAD_CENTER")
wait("Downloading audio…")
wait("Pause",15);capture("playing")
key("DPAD_RIGHT");wait_until("seek moves at least five seconds",lambda ui:any(x.get("text","").startswith("0:0") and x.get("text","")[-1:] in "56789" for x in ui))
key("DPAD_CENTER");wait("Play");capture("paused")
key("BACK");wait("Visual Voicemail");wait("5550101")
# Same selected row must reopen; read marker has been updated after actual playback.
key("DPAD_CENTER");wait("Pause");wait("5550101")
press_menu("Mark as unread")
key("BACK");wait("Visual Voicemail");wait("2 unheard")
key("DPAD_CENTER");wait("Pause")
press_menu("Delete voicemail")
wait("Delete this message");capture("delete-confirm")
key("BACK");wait("Voicemail")
press_menu("Delete voicemail");wait("Delete this message")
# Confirmation is initially Cancel; choose positive deliberately.
key("DPAD_RIGHT");key("DPAD_CENTER")
wait("Visual Voicemail");wait("5550102")
assert not shows(snapshot(),"5550101")
print("PASS production inbox, auto-download/play, seek/pause, selected row, read/unread, delete cancel and confirmation",flush=True)

open_mode("setup");wait("Connect your mailbox");capture("connect")
key("DPAD_CENTER");wait("Send one Visual Voicemail status SMS")
key("DPAD_RIGHT");key("DPAD_CENTER")
wait("Checking your mailbox");capture("checking")
wait("Carrier server");wait("fixture.imsvm.com");capture("review")
key("DPAD_CENTER");wait("Loading messages");capture("sync")
wait("5550101");capture("connected")
print("PASS production one-time explicit mailbox status/host approval and automatic first sync",flush=True)

open_mode("offline");wait("Offline");wait("Saved messages");capture("offline")
open_mode("empty");wait("No voicemails");capture("empty")
print("PASS offline and genuine synced-empty are distinct",flush=True)
# Theme images from the native system-follow state, not mockup artwork.
original=shell("settings","get","secure","ui_night_mode")
try:
    shell("cmd","uimode","night","yes")
    open_mode("inbox");wait("2 unheard");capture("dark-inbox")
    key("DPAD_DOWN");key("DPAD_CENTER");wait("Pause");capture("dark-player")
    # A synthetic incoming emulator call must supersede playback. No real number or carrier is dialed.
    adb("emu","gsm","call","5550199")
    wait_until("incoming call supersedes player",lambda ui:shows(ui,"5550199") or shows(ui,"Incoming"))
    adb("emu","gsm","cancel","5550199")
    wait("Play");assert not shows(snapshot(),"Pause")
    print("PASS dark UI + simulated incoming call interrupts voicemail playback",flush=True)
finally:
    adb("emu","gsm","cancel","5550199")
    shell("cmd","uimode","night",{"1":"no","2":"yes"}.get(original,"auto"))

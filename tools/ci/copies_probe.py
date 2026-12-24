"""Opens an app by every way in, in many orders, and says which screens end up twice and how many Backs it takes to leave.

copies_probe.py <app> <apk>. Everything goes through adb, so it runs on any build: also on the one people have now.
"""
import itertools
import os
import re
import subprocess
import sys
import time

LAUNCH = "-a android.intent.action.MAIN -c android.intent.category.LAUNCHER"
DL = "/sdcard/Download"


def ways(pkg, launcher):
    return {
        # as Shomer Launcher's Launch.app sends it
        "icon": f"{LAUNCH} -f 0x10200000 -n {pkg}/{launcher}",
        # as getLaunchIntentForPackage gives it to Store's and Settings' Open button: it names the package too
        "open": f"{LAUNCH} -f 0x10000000 -p {pkg} -n {pkg}/{launcher}",
    }


PHONE = "com.shomer.phone"
FILES = "com.shomer.files"
ZH = "me.zhanghai.android.files"
APPS = {
    "phone": dict(
        pkg=PHONE, launcher=".activities.SplashActivity.Green",
        ways={
            "dial-app": f"-a android.intent.action.DIAL -p {PHONE}",
            "dial-5": f"-a android.intent.action.DIAL -d tel:5 -p {PHONE}",
            "dial-7": f"-a android.intent.action.DIAL -d tel:7 -p {PHONE}",
            "tel-link": f"-a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d tel:5551234 -p {PHONE}",
            "call-key": f"root -a android.intent.action.CALL_BUTTON -p {PHONE}",
            "missed-card": f"root -a com.shomer.phone.action.MISSED_CALL_OPEN -n {PHONE}/.activities.MissedCallActionActivity",
            "call-log": f"-a android.intent.action.VIEW -t vnd.android.cursor.dir/calls -p {PHONE}",
            "hold-3-at-home": f"root -a com.shomer.phone.action.SPEED_DIAL --ei com.shomer.phone.extra.DIGIT 3 -p {PHONE}",
            "settings": f"-a android.intent.action.APPLICATION_PREFERENCES -p {PHONE}",
        },
        mixes=["icon +KEYCODE_5 icon", "icon +KEYCODE_5 open", "icon +KEYCODE_5 dial-7", "icon +KEYCODE_5 call-key", "icon +KEYCODE_5 missed-card",
               "dial-5 dial-7 dial-app tel-link", "dial-app icon dial-app icon", "icon open missed-card call-key icon",
               "missed-card open dial-5 icon"]),
    "files": dict(
        pkg=FILES, launcher=f"{ZH}.filelist.FileListActivity",
        ways={
            "folder": f"-a android.intent.action.VIEW -d file://{DL} -t vnd.android.document/directory -n {FILES}/{ZH}.filelist.FileListActivity",
            "zip": f"-a android.intent.action.VIEW -d file://{DL}/a.zip -t application/zip -n {FILES}/{ZH}.filelist.FileListActivity",
            "downloads": f"-a android.intent.action.VIEW_DOWNLOADS -p {FILES}",
            "ftp-card": f"root -n {FILES}/{ZH}.ftpserver.FtpServerActivity",
            "settings": f"-a android.intent.action.APPLICATION_PREFERENCES -p {FILES}",
            "text": f"-a android.intent.action.VIEW -d file://{DL}/a.txt -t text/plain -n {FILES}/{ZH}.viewer.text.TextEditorActivity",
        },
        mixes=["ftp-card open icon ftp-card", "folder icon folder icon", "icon folder open zip", "settings icon open settings"]),
    "print": dict(
        pkg="com.shomer.print", launcher="com.print.xp3.MainActivity",
        ways={
            "pdf": f"-a android.intent.action.VIEW -d file://{DL}/a.pdf -t application/pdf -p com.shomer.print",
            "share": f"-a android.intent.action.SEND -t application/pdf --eu android.intent.extra.STREAM file://{DL}/a.pdf -p com.shomer.print",
            "job-card": "-f 0x30000000 --ei job 1 -n com.shomer.print/com.print.xp3.MainActivity",
        },
        mixes=["pdf open icon share", "job-card open icon job-card", "icon share open pdf icon"]),
    "calendar": dict(
        pkg="com.shomer.calendar", launcher=".MainActivity",
        ways={
            "zmanim-card": "-a com.shomer.calendar.action.ZMANIM --el date 20811 -p com.shomer.calendar",
            "zmanim-card-next-day": "-a com.shomer.calendar.action.ZMANIM --el date 20812 -p com.shomer.calendar",
            "zmanim-inside": "root -n com.shomer.calendar/.ZmanimActivity",
        },
        mixes=["zmanim-card open icon zmanim-card", "icon zmanim-inside zmanim-card icon", "zmanim-card icon zmanim-card icon"]),
    "keyboard": dict(
        pkg="com.shomer.keyboard", launcher="io.github.sspanak.tt9.preferences.PreferencesActivity",
        ways={
            "from-keyboard": "root -f 0x10008000 --es screen Appearance -n com.shomer.keyboard/io.github.sspanak.tt9.preferences.PreferencesActivity",
            "keyboard-settings": "-a android.intent.action.MAIN -n com.shomer.keyboard/io.github.sspanak.tt9.preferences.PreferencesActivity",
        },
        mixes=["from-keyboard open icon", "keyboard-settings open icon from-keyboard open"]),
}

APP = sys.argv[1]
APK = sys.argv[2]
app = APPS[APP]
PKG = app["pkg"]
WAYS = {**ways(PKG, app["launcher"]), **app["ways"]}
SHOTS = os.path.join(os.environ.get("RUNNER_TEMP", "/tmp"), "copies", APP)
os.makedirs(SHOTS, exist_ok=True)


def sh(line, check=True):
    done = subprocess.run(("adb", "shell", line), text=True, timeout=60, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    assert not check or done.returncode == 0, f"{line}: {done.stdout}"
    return done.stdout


def short(component):
    name = component.split("/")[1]
    return "MainActivity" if "SplashActivity." in name else name.split(".")[-1]


def tasks():
    """This app's screens, bottom to top, for each task that holds any."""
    found = {}
    for line in sh("dumpsys activity activities").splitlines():
        seen = re.search(r"^\s*\* Hist\s+#\d+: ActivityRecord\{\S+ \S+ (\S+/\S+) t(\d+)( f\})?", line)
        if seen and seen.group(1).startswith(PKG + "/") and not seen.group(3):
            found.setdefault(seen.group(2), []).insert(0, short(seen.group(1)))
    return found


def top():
    for line in sh("dumpsys activity activities").splitlines():
        if "mResumedActivity" in line:
            seen = re.search(r" (\S+/[^\s}]+)", line)
            if seen:
                return seen.group(1)
    return ""


def shot(name):
    with open(os.path.join(SHOTS, name + ".png"), "wb") as picture:
        picture.write(subprocess.check_output(("adb", "exec-out", "screencap", "-p"), timeout=30))


def enter(way):
    if way.startswith("+"):  # a key inside the app
        sh("input keyevent " + way[1:])
        time.sleep(1.5)
        return
    sh("input keyevent HOME")
    time.sleep(0.8)
    args = WAYS[way]
    line = "am start " + args
    if args.startswith("root "):
        line = "su 0 am start " + args[5:]
    out = sh(line, check=False)
    if "Error" in out or "Exception" in out:
        print(f"  ! {way}: {out.strip()[:300]}", flush=True)
    time.sleep(2)


def run(steps, picture=False):
    sh(f"input keyevent HOME; am force-stop {PKG}")
    time.sleep(0.5)
    for step in steps:
        enter(step)
    end = tasks()
    if picture:
        shot("-".join(steps).replace("+", "key"))
    copies = [name for screens in end.values() for name in sorted(set(screens)) if screens.count(name) > 1]
    path = []
    while len(path) < 9 and (now := top()).startswith(PKG + "/"):
        path.append(short(now))
        sh("input keyevent BACK")
        time.sleep(0.9)
    print(f"{'COPY ' if copies else 'ok   '}{APP}: {' > '.join(steps)} | screens {list(end.values())} | "
          f"{len(path)} Back: {' > '.join(path)}", flush=True)
    return copies


installed = subprocess.run(("adb", "install", "-r", "-g", APK), text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT).stdout
print(installed)
assert "Success" in installed
print(sh(f"dumpsys package {PKG} | grep -m2 version"))
if APP == "phone":
    print(sh(f"cmd role add-role-holder android.app.role.DIALER {PKG}", check=False))
if APP == "files":
    sh(f"appops set {PKG} MANAGE_EXTERNAL_STORAGE allow", check=False)
sh(f"mkdir -p {DL}; echo hello > {DL}/a.txt; echo x > {DL}/a.zip; echo %PDF-1.4 > {DL}/a.pdf")

enter("icon")
time.sleep(6)
shot("first-opening")
print("on top:", top())
assert tasks(), "the icon opened no screen, so counting would say nothing"

orders = [[way] for way in WAYS] + [list(pair) for pair in itertools.product(WAYS, repeat=2)]
orders += [mix.split() for mix in app["mixes"]]
orders += [list(order) for order in itertools.permutations(["icon", "open", *list(app["ways"])[:1]])]
bad = 0
for order in orders:
    try:
        bad += bool(run(order, picture=len(order) == 1 or len(order) > 2))
    except (subprocess.SubprocessError, AssertionError) as error:
        print(f"  ! {order}: {error}", flush=True)
print(f"TOTAL {APP}: {bad} of {len(orders)} orders left a screen twice", flush=True)

#!/usr/bin/env bash
# run.sh <package> <app.apk> <outdir>: every main screen in Light and Dark on a fresh Android 11 emulator the size of the TCL Flip 2.
set -euo pipefail
pkg=$1 apk=$2 out=$3 here=$(dirname "$0")
mkdir -p "$out"
image='system-images;android-30;default;x86_64'
sdkmanager 'emulator' "$image" >/dev/null
echo no | avdmanager create avd --name theme --package "$image" --device pixel_2 --force
sudo rm -rf /usr/share/dotnet /opt/ghc /usr/local/.ghcup /usr/local/share/boost "$AGENT_TOOLSDIRECTORY/CodeQL"
sudo chgrp "$(id -gn)" /dev/kvm; sudo chmod g+rw /dev/kvm
emulator -avd theme -port 5554 -accel on -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -memory 2048 -no-snapshot -wipe-data >"$out/emulator.log" 2>&1 &
emulator_pid=$!
trap 'timeout 20 adb logcat -d -b crash > "$out/crash.log" || true; kill $emulator_pid 2>/dev/null || true' EXIT
timeout 180s adb wait-for-device
for ((try=0; try<120; try++)); do [[ $(adb shell getprop sys.boot_completed | tr -d '\r') == 1 ]] && break; sleep 2; done
adb root; sleep 3; timeout 60s adb wait-for-device
adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard
for setting in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global "$setting" 0; done
adb shell wm size 240x320; adb shell wm density 120
adb shell settings put secure show_ime_with_hard_keyboard 0
adb install -g "$apk"
[[ -f $here/setup.sh ]] && bash "$here/setup.sh" "$pkg" "$out"
failed=0
python3 "$here/theme_pics.py" "$pkg" "$here/plan.json" "$out" || failed=1
[[ -f $here/upgrade.sh ]] && { bash "$here/upgrade.sh" "$pkg" "$out" || failed=1; }
exit "$failed"

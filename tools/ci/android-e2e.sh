#!/usr/bin/env bash
set -euo pipefail
trap 'echo "android-e2e.sh: line $LINENO failed: $BASH_COMMAND" >&2' ERR

# Use a fresh, non-Google AOSP device. Do not point this check at a physical phone.
image='system-images;android-30;default;x86_64'
sdkmanager 'emulator' "$image"
echo no | avdmanager create avd --name shomer-e2e --package "$image" --device pixel_2 --force
# Runner disks vary (4-7 GB free) and the emulator needs about 7.4 GB for its default
# data partition; drop preinstalled toolchains this job never uses.
sudo rm -rf /usr/share/dotnet /opt/ghc /usr/local/.ghcup /usr/local/share/boost "$AGENT_TOOLSDIRECTORY/CodeQL"; df -h /
test -c /dev/kvm
sudo chgrp "$(id -gn)" /dev/kvm
sudo chmod g+rw /dev/kvm

export ANDROID_SERIAL=emulator-5554
emulator -avd shomer-e2e -port 5554 -accel on -no-window -no-audio -no-boot-anim \
  -gpu swiftshader_indirect -memory 2048 -no-snapshot -wipe-data >"$RUNNER_TEMP/emulator.log" 2>&1 &
emulator_pid=$!
diagnostics() {
  status=$?
  trap - EXIT
  if [[ $status != 0 ]]; then
    tail -n 100 "$RUNNER_TEMP/emulator.log" >&2 || true
    timeout 10s adb logcat -d -t 200 AndroidRuntime:E '*:S' >&2 || true
  fi
  kill "$emulator_pid" 2>/dev/null || true
  exit "$status"
}
trap diagnostics EXIT

timeout 180s adb wait-for-device
for ((try=0; try<120; try++)); do
  if [[ $(adb shell getprop sys.boot_completed | tr -d '\r') == 1 ]]; then
    break
  fi
  sleep 2
done
[[ $(adb shell getprop sys.boot_completed | tr -d '\r') == 1 ]]
[[ $(adb shell getprop ro.build.version.sdk | tr -d '\r') == 30 ]]
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
for setting in window_animation_scale transition_animation_scale animator_duration_scale; do
  adb shell settings put global "$setting" 0
done
# The Flip 2's inner screen: 240x320 at about 120 dpi (pixel_2's 1080x1920 hides layout problems)
adb shell wm size 240x320
adb shell wm density 120

# Shared CI inputs already verified against the run's commit and manifest.
# Keep the former local entry route available when no shared input is given.
if [[ -n ${QA_INPUTS:-} ]]; then
  adb shell svc data disable
  adb shell svc wifi disable
  adb push "$QA_INPUTS/shomerdump.jar" /data/local/tmp/shomerdump.jar
  case "${SHOMER_CHECKS:?}" in
    profile-benchmark)
      adb root
      timeout 60s adb wait-for-device
      SHOMER_PACKAGE=com.shomer.phone SHOMER_PROFILE_BENCHMARK=1 python3 tools/ci/phone_profile_benchmark.py
      ;;
    smoke)
      adb install "$QA_INPUTS/debug.apk"
      python3 tools/ci/android_smoke.py
      ;;
    missed-dismiss|missed-dead-process|missed-history)
      adb install "$QA_INPUTS/debug.apk"
      adb shell cmd role add-role-holder android.app.role.DIALER com.shomer.phone.debug
      adb shell pm disable-user --user 0 com.android.dialer || true
      SHOMER_MISSED_GROUP="$SHOMER_CHECKS" python3 tools/ci/missed_calls_smoke.py
      ;;
    voicemail)
      # Synthetic internal debug publisher only; no USSD, carrier MWI spoof, dialing, or real voicemail.
      adb install -g "$QA_INPUTS/debug.apk"
      adb shell cmd role add-role-holder android.app.role.DIALER com.shomer.phone.debug
      python3 tools/ci/voicemail_smoke.py
      python3 tools/ci/mailbox_setup_ui.py
      SHOMER_PACKAGE=com.shomer.phone.debug python3 tools/ci/visual_voicemail_ui.py
      SHOMER_PACKAGE=com.shomer.phone.debug python3 tools/ci/voicemail_diag_ui.py debug
      adb install -g "$QA_INPUTS/release-test.apk"
      adb shell cmd role add-role-holder android.app.role.DIALER com.shomer.phone
      SHOMER_PACKAGE=com.shomer.phone python3 tools/ci/voicemail_diag_ui.py release
      SHOMER_PACKAGE=com.shomer.phone python3 tools/ci/mailbox_release_ui.py
      ;;
    copies)
      adb install -g "$QA_INPUTS/debug.apk"
      python3 tools/ci/phone_copies.py
      ;;
    public-details-joint)
      # Existing signed public Contacts release is only installed in this wiped test emulator.
      # It is not re-signed and will not share private rows with the debug Phone variant.
      adb install -g "$QA_INPUTS/contacts-public-0.1.8.apk"
      adb install -g "$QA_INPUTS/debug.apk"
      SHOMER_PACKAGE=com.shomer.phone.debug SHOMER_CONTACTS_PACKAGE=com.shomer.contacts \
        python3 tools/ci/public_detail_joint.py
      ;;
    message-key)
      # Signed alike by the throwaway run key; actual signature-protected APP_EMAIL
      # handoff, with no production signing keys and no real SMS/calls.
      adb root
      timeout 60s adb wait-for-device
      adb install -g "$QA_INPUTS/messages-key-test.apk"
      adb install -g "$QA_INPUTS/release-test.apk"
      adb shell cmd role add-role-holder android.app.role.SMS com.shomer.messages
      adb shell pm disable-user --user 0 com.android.email || true
      adb shell pm disable-user --user 0 com.android.messaging || true
      SHOMER_PACKAGE=com.shomer.phone python3 tools/ci/message_key_joint.py
      ;;
    features-debug)
      SHOMER_FEATURES_GROUP=standard SHOMER_PACKAGE=com.shomer.phone.debug python3 tools/ci/features_smoke.py debug "$QA_INPUTS/debug.apk"
      ;;
    features-debug-fake-line)
      SHOMER_FEATURES_GROUP=fake-line SHOMER_PACKAGE=com.shomer.phone.debug python3 tools/ci/features_smoke.py debug "$QA_INPUTS/debug.apk"
      ;;
    features-release)
      SHOMER_PACKAGE=com.shomer.phone python3 tools/ci/features_smoke.py release "$QA_INPUTS/release-test.apk"
      ;;
    features-old)
      SHOMER_PACKAGE=com.shomer.phone python3 tools/ci/features_smoke.py old "$QA_INPUTS/old.apk"
      ;;
    *) echo "Unknown Phone QA group: $SHOMER_CHECKS" >&2; exit 1 ;;
  esac
  exit 0
fi

shopt -s nullglob
apks=(app/build/outputs/apk/foss/debug/*.apk)
(( ${#apks[@]} == 1 ))
adb shell svc data disable
adb shell svc wifi disable
# The dial screen redraws its blinking cursor every 530 ms, so "uiautomator dump" never sees
# the idle second it waits for and writes nothing. Build a small dumper that reads the screen
# through the same uiautomator classes without that wait.
build_tools=$(ls -d "$ANDROID_HOME"/build-tools/*/ | sort -V | tail -1)
dump_out="$RUNNER_TEMP/shomerdump"
mkdir -p "$dump_out"
javac -source 11 -target 11 -nowarn -cp "$ANDROID_HOME/platforms/android-36/android.jar" \
  -d "$dump_out" tools/ci/ShomerDump.java
"$build_tools/d8" --min-api 30 --lib "$ANDROID_HOME/platforms/android-36/android.jar" \
  --output "$dump_out/shomerdump.jar" "$dump_out/ShomerDump.class"
adb push "$dump_out/shomerdump.jar" /data/local/tmp/shomerdump.jar
if [[ ${SHOMER_CHECKS:-smoke} == features ]]; then
  failed=0
  # each of these installs the build it checks: debug, minified release, and an older release when one is given
  SHOMER_PACKAGE=com.shomer.phone.debug python3 tools/ci/features_smoke.py debug "${apks[0]}" || failed=1
  SHOMER_PACKAGE=com.shomer.phone python3 tools/ci/features_smoke.py release "$SHOMER_RELEASE_APK" || failed=1
  if [[ -n ${SHOMER_OLD_APK:-} ]]; then
    SHOMER_PACKAGE=com.shomer.phone python3 tools/ci/features_smoke.py old "$SHOMER_OLD_APK" || failed=1
  fi
  [[ $failed == 0 ]]
elif [[ ${SHOMER_CHECKS:-smoke} == copies ]]; then
  adb install -g "${apks[0]}"
  python3 tools/ci/phone_copies.py
else
  adb install "${apks[0]}"
  python3 tools/ci/android_smoke.py
  python3 tools/ci/missed_calls_smoke.py
fi

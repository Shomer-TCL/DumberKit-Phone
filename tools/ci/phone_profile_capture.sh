#!/usr/bin/env bash
set -euo pipefail
# Internal capture only. The enclosing android-e2e harness creates a wiped API30
# AOSP emulator, disables both radios and installs the exact verified dump helper.
[[ $ANDROID_SERIAL == emulator-5554 && ${SHOMER_PROFILE_CAPTURE:-0} == 1 ]]
pkg=com.shomer.phone
export SHOMER_PACKAGE=$pkg
out="$RUNNER_TEMP/phone-profile-evidence"
mkdir -p "$out"
test -s "$QA_INPUTS/profile-capture-ONLY.apk"
[[ $(adb shell getprop ro.kernel.qemu | tr -d '\r') == 1 ]]
[[ $(adb shell getprop ro.build.version.sdk | tr -d '\r') == 30 ]]
[[ $(adb shell getprop ro.build.type | tr -d '\r') =~ ^(eng|userdebug)$ ]]
[[ $(adb shell getprop ro.hardware | tr -d '\r') =~ ^(ranchu|goldfish)$ ]]
adb shell svc data disable
adb shell svc wifi disable
# Never uninstall or clear an existing app; refuse any non-wiped target.
if adb shell pm path "$pkg" | grep -q '^package:'; then
  echo "Capture requires a fresh emulator without installed Phone" >&2; exit 1
fi
adb root
timeout 60s adb wait-for-device
[[ $(adb shell id -u | tr -d '\r') == 0 ]]
adb install -g "$QA_INPUTS/profile-capture-ONLY.apk"
sha256sum "$QA_INPUTS/profile-capture-ONLY.apk" > "$out/capture-apk.sha256"
receiver="$pkg/androidx.profileinstaller.ProfileInstallReceiver"
python3 tools/ci/phone_profile_journey.py prepare
adb shell am broadcast -a androidx.profileinstaller.action.SKIP_FILE -n "$receiver" \
  --es EXTRA_SKIP_FILE_OPERATION WRITE_SKIP_FILE | tee "$out/skip-file.txt" | grep -F 'result=10'
adb shell am force-stop "$pkg"
# Single base APK only; profman matches the exact dex checksums.
apk=$(adb shell pm path "$pkg" | tr -d '\r' | sed -n 's/^package://p')
[[ $apk == /data/app/*/base.apk && $apk != *$'\n'* ]]
cur="/data/misc/profiles/cur/0/$pkg/primary.prof"
ref="/data/misc/profiles/ref/$pkg/primary.prof"
dump_if_present() {
  local profile=$1 target=$2
  if adb shell test -s "$profile"; then
    adb shell profman --dump-classes-and-methods --profile-file="$profile" --apk="$apk" > "$target"
  else
    : > "$target"
  fi
}
for trial in 1 2; do
  adb shell am force-stop "$pkg"
  adb shell cmd package compile --reset "$pkg"
  # Detect accidental preinstalled baseline data before the controlled journey.
  dump_if_present "$cur" "$out/before-$trial-current.txt"
  dump_if_present "$ref" "$out/before-$trial-reference.txt"
  if grep -Eq '^[HSP]*L[^;]+;' "$out"/before-"$trial"-*.txt; then
    echo "Unexpected profile rules after reset" >&2; exit 1
  fi
  for cycle in 1 2 3 4; do
    python3 tools/ci/phone_profile_journey.py cycle | tee "$out/journey-$trial-$cycle.txt"
  done
  dump_if_present "$cur" "$out/observed-$trial-current.txt"
  dump_if_present "$ref" "$out/observed-$trial-reference.txt"
  grep -Eq '^[HSP]*L[^;]+;' "$out"/observed-"$trial"-*.txt
done
python3 tools/ci/phone_profile_rules.py --self-test
python3 tools/ci/phone_profile_rules.py \
  --first "$out/observed-1-current.txt" "$out/observed-1-reference.txt" \
  --second "$out/observed-2-current.txt" "$out/observed-2-reference.txt" \
  --out "$out/observed-baseline-prof.txt" | tee "$out/summary.txt"
sha256sum "$out/observed-baseline-prof.txt" >> "$out/capture-apk.sha256"

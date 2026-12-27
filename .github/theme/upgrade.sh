#!/usr/bin/env bash
# upgrade.sh <package> <outdir>: what an older version could have stored, and the look it gives after the update.
# The settings file is written as that version left it, then the app is opened (phone on Light, then on Dark).
pkg=$1 out=$2 here=$(dirname "$0") dir=/data/data/$1/shared_prefs
main=$(cat "$here/main.txt")
prefs() { # name=value lines on stdin
  { echo "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map>"; cat; echo '</map>'; } > /tmp/Prefs.xml
  adb shell am force-stop "$pkg"; adb push /tmp/Prefs.xml "$dir/Prefs.xml" >/dev/null
  adb shell "chown \$(stat -c %u:%g $dir) $dir/Prefs.xml; chmod 660 $dir/Prefs.xml; restorecon $dir/Prefs.xml"
}
int() { python3 -c "import sys; v=int(sys.argv[2],16); print('<int name=\"%s\" value=\"%d\" />' % (sys.argv[1], v-(1<<32) if v>>31 else v))" "$1" "$2"; }
look() {
  for mode in no yes; do
    adb shell cmd uimode night $mode; sleep 1; adb shell "$main" >/dev/null; sleep 3
    adb exec-out screencap -p > "$out/upgrade-$1-$([[ $mode == no ]] && echo light || echo dark).png"; adb shell am force-stop "$pkg"
  done
}
common='<boolean name="shomer_modern_default_checked" value="true" /><boolean name="port_light_default_checked" value="true" /><int name="app_run_count" value="9" /><string name="app_id">'$pkg'</string>'
sysoff='<boolean name="is_using_system_theme" value="false" />'
echo "$common" | prefs; look nothing
{ echo "$common$sysoff"; int background_color FF0B0E13; int text_color FFF2F4F7; int primary_color_2 FF3D8BFF; } | prefs; look old-dark-default
{ echo "$common$sysoff"; int background_color FFFFFFFF; int text_color FF333333; int primary_color_2 FFFFFFFF; int accent_color FF3D8BFF; } | prefs; look picked-white
{ echo "$common$sysoff"; int background_color FF161616; int text_color FFEEEEEE; int primary_color_2 FFC62828; } | prefs; look picked-dark-red
{ echo "$common"; echo '<boolean name="is_using_system_theme" value="true" />'; int background_color FF0B0E13; int text_color FFF2F4F7; int primary_color_2 FFEF6C00; } | prefs; look system-orange
adb logcat -d -b crash | grep -A12 "$pkg" && exit 1
exit 0

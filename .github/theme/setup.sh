#!/usr/bin/env bash
# Phone as the default dialer, made-up contacts and a made-up call log
pkg=$1
adb shell cmd role add-role-holder android.app.role.DIALER "$pkg"
adb shell pm disable-user --user 0 com.android.dialer
raw=content://com.android.contacts/raw_contacts data=content://com.android.contacts/data
row() { adb shell "content insert --uri $data --bind raw_contact_id:i:$1 --bind mimetype:s:vnd.android.cursor.item/$2 $3"; }
person() { # name number [email]
  adb shell "content insert --uri $raw --bind account_type:n: --bind account_name:n:"
  id=$(adb shell "content query --uri $raw --projection _id" | grep -o '_id=[0-9]*' | cut -d= -f2 | sort -n | tail -1)
  row "$id" name "--bind data1:s:$1"
  row "$id" phone_v2 "--bind data1:s:$2 --bind data2:i:2"
  if [[ -n ${3:-} ]]; then
    row "$id" email_v2 "--bind data1:s:$3 --bind data2:i:1"; row "$id" note "--bind data1:s:Neighbor"
    row "$id" phone_v2 "--bind data1:s:2025550109 --bind data2:i:3"
  fi
}
person Aaron 2025550101 aaron@example.com
person Berel 2025550102; person Chaim 2025550103; person Dovid 2025550104; person Esther 2025550105; person Faigy 2025550106
adb shell "content update --uri $raw --bind starred:i:1 --where _id=2"
now=$(adb shell date +%s)
call() { # number type minutes-ago seconds
  adb shell "content insert --uri content://call_log/calls --bind number:s:$1 --bind presentation:i:1 --bind type:i:$2 --bind date:l:$(( (now - $3 * 60) * 1000 )) --bind duration:i:$4 --bind new:i:0 --bind is_read:i:1"
}
call 2025550101 1 5 75; call 2025550102 2 40 130; call 2025550199 3 90 0; call 2025550104 5 200 0; call 2025550105 2 1500 20; call 2025550101 3 3000 0
sleep 3

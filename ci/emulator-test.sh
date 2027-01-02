#!/bin/bash
# يشغّل التطبيق على محاكي، يجرّب كل حركات الأصابع بيد وهمية كاملة، ويصوّر.
set -x
mkdir -p shots
APK=$(ls apk/*.apk | head -1)
adb install -r -g "$APK"
# ARCore للمحاكي (إذا نزل) — حتى نجرّب تثبيت الشاشات بالغرفة
for a in arcore/*.apk; do [ -f "$a" ] && adb install -r "$a"; done
adb logcat -c
adb shell settings put secure immersive_mode_confirmations confirmed
PKG=com.fadaa.vr/.MainActivity
cmd()  { adb shell "am start -n $PKG --es cmd 'fixedpose;$1'" >/dev/null 2>&1; }
shot() { sleep "$2"; adb exec-out screencap -p > "shots/$1.png"; }

adb shell "am start -n $PKG --es cmd 'fixedpose;mono;env:room'"
shot 01_tutorial 30
cmd "tutorial:off";        shot 02_home 6
cmd "open:youtube";        shot 03_youtube 25
cmd "g:click";             shot 04_click 3
cmd "g:resize";            shot 05_resize_mid 1.6
                           shot 06_resize_after 2.5
cmd "g:move";              shot 07_move_mid 1.6
                           shot 08_move_after 2.5
cmd "g:scroll";            shot 09_scroll_mid 1.6
                           shot 10_scroll_after 2.5
cmd "g:fist";              shot 11_fist_menu 3
cmd "g:fist";              shot 12_fist_again 3
cmd "g:close";             shot 13_closed 3
cmd "g:reopen";            shot 14_reopened 6
cmd "tab:controls;home:show"; shot 15_controls_tab 5
cmd "stereo";              shot 16_stereo 8

adb logcat -d -v time > shots/logcat_full.txt
grep -E "Fadaa|AndroidRuntime|FATAL|shader|GLSL|link" shots/logcat_full.txt > shots/logcat_app.txt || true
adb shell pidof com.fadaa.vr > shots/pid.txt || echo "DEAD" > shots/pid.txt
set +x
echo '===== PID'; cat shots/pid.txt
echo '===== AR'; grep -E "FadaaAR|Fadaa .*ARCore" shots/logcat_app.txt | tail -8
echo '===== GESTURES'; grep -E "FadaaShell|FadaaGesture" shots/logcat_app.txt
exit 0

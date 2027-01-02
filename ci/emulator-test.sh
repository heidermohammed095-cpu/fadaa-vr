#!/bin/bash
# يشغّل التطبيق على محاكي، يمرّ على كل الشاشات، ويصوّرها.
set -x
mkdir -p shots
APK=$(ls apk/*.apk | head -1)
adb install -r -g "$APK"
adb logcat -c
# رسالة "Viewing full screen" تطلع أول مرة وتغطي نص الشاشة
adb shell settings put secure immersive_mode_confirmations confirmed
PKG=com.fadaa.vr/.MainActivity
# كل أمر ويّاه fixedpose: إذا التطبيق انعاد تشغيله ما يميل المنظر
cmd()  { adb shell "am start -n $PKG --es cmd 'fixedpose;$1'" >/dev/null 2>&1; }
shot() { sleep "$2"; adb exec-out screencap -p > "shots/$1.png"; }

adb shell "am start -n $PKG --es cmd 'fixedpose;mono;env:room;home:show'"
shot 01_home_room_mono 30
cmd "env:campfire";               shot 02_campfire 8
cmd "tab:env";                    shot 03_tab_env 5
cmd "tab:screens";                shot 04_tab_screens 4
cmd "tab:controls";               shot 05_tab_controls 4
cmd "tab:mode";                   shot 06_tab_mode 4
cmd "tab:apps;open:youtube";      shot 07_youtube 30
cmd "open:gemini";                shot 08_gemini 25
cmd "kb";                         shot 09_keyboard 6
cmd "arrange";                    shot 10_arranged 6
cmd "scale:1.6";                  shot 11_scaled 5
cmd "env:desert";                 shot 12_desert 8
cmd "env:snow";                   shot 13_snow 8
cmd "env:forest";                 shot 14_forest 8
cmd "env:room;handtest:0.42";     shot 15_room_hand 6
adb shell input tap 1200 540;     shot 16_after_tap 5
cmd "stereo";                     shot 17_stereo 8
cmd "closeall;home:show;mono";    shot 18_home_again 8

adb logcat -d -v time > shots/logcat_full.txt
grep -E "Fadaa|AndroidRuntime|FATAL|shader|GLSL|link" shots/logcat_full.txt > shots/logcat_app.txt || true
adb shell pidof com.fadaa.vr > shots/pid.txt || echo "DEAD" > shots/pid.txt
ls -la shots
set +x
echo '===== PID'; cat shots/pid.txt
echo '===== APP LOG'; tail -n 200 shots/logcat_app.txt
exit 0

#!/bin/bash
# يشغّل التطبيق على محاكي، يجرّب كل الحركات بيد وهمية، ويصوّر.
set -x
mkdir -p shots
APK=$(ls apk/*.apk | head -1)
adb install -r -g "$APK"
adb logcat -c
adb shell settings put secure immersive_mode_confirmations confirmed
PKG=com.fadaa.vr/.MainActivity
cmd()  { adb shell "am start -n $PKG --es cmd 'fixedpose;$1'" >/dev/null 2>&1; }
shot() { sleep "$2"; adb exec-out screencap -p > "shots/$1.png"; }

adb shell "am start -n $PKG --es cmd 'fixedpose;mono;env:room'"
shot 01_tutorial_first_run 30
cmd "tutorial:off";               shot 02_home 6
cmd "tab:apps;open:youtube";      shot 03_youtube 25
cmd "hand:drag";                  shot 04_drag_mid 1.6
                                  shot 05_drag_after 2.5
cmd "hand:resize";                shot 06_resize_mid 1.6
                                  shot 07_resize_after 2.5
cmd "hand:hold";                  shot 08_hold_progress 1.0
                                  shot 09_hold_moving 1.2
                                  shot 10_hold_after 2.5
cmd "hand:twohand";               shot 11_twohand_mid 1.8
                                  shot 12_twohand_after 2.5
cmd "kb";                         shot 13_keyboard 5
cmd "env:campfire";               shot 14_campfire 8
cmd "tutorial";                   shot 15_tutorial_again 5
cmd "tutorial:off;stereo";        shot 16_stereo 8

adb logcat -d -v time > shots/logcat_full.txt
grep -E "Fadaa|AndroidRuntime|FATAL|shader|GLSL|link" shots/logcat_full.txt > shots/logcat_app.txt || true
adb shell pidof com.fadaa.vr > shots/pid.txt || echo "DEAD" > shots/pid.txt
set +x
echo '===== PID'; cat shots/pid.txt
echo '===== SHELL'; grep FadaaShell shots/logcat_app.txt
exit 0

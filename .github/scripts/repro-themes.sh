#!/bin/bash
# פותח את האפליקציה באמולטור, נכנס ל"ערכות נושא" ומדפיס את השגיאה אם היא קורסת
set -x
APK=app/build/outputs/apk/debug/app-debug.apk
adb install -r -g "$APK"
adb logcat -c
adb shell monkey -p com.kitzurim.app -c android.intent.category.LAUNCHER 1
sleep 8
adb shell wm size
sz=$(adb shell wm size | grep -o "[0-9]*x[0-9]*" | tail -1)
W=${sz%x*}; H=${sz#*x}
SX=$((W/2)); Y1=$((H*3/4)); Y2=$((H/4))
found=""
for i in $(seq 1 12); do
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null
  adb pull /sdcard/ui.xml ui.xml >/dev/null
  echo "--- screen $i ---"
  grep -o 'text="[^"]*"' ui.xml | head -60
  b=$(grep -o 'text="ערכות נושא"[^>]*bounds="[^"]*"' ui.xml | head -1 | grep -o 'bounds="[^"]*"')
  if [ -n "$b" ]; then found="$b"; break; fi
  adb shell input swipe $SX $Y1 $SX $Y2 400
  sleep 2
done
echo "FOUND: $found"
if [ -n "$found" ]; then
  nums=$(echo "$found" | grep -o '[0-9]\+')
  set -- $nums
  x=$(( ($1 + $3) / 2 )); y=$(( ($2 + $4) / 2 ))
  adb shell input tap $x $y
  sleep 6
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null; adb pull /sdcard/ui.xml ui.xml >/dev/null
  echo "--- after tap ---"; grep -o 'text="[^"]*"' ui.xml | head -40
  # גוללים בדף כדי שכל החלקים יצוירו
  for j in 1 2 3 4 5 6; do adb shell input swipe $SX $Y1 $SX $Y2 400; sleep 2; done
fi
echo "===== CRASH LOG ====="
adb logcat -d -b crash
echo "===== AndroidRuntime ====="
adb logcat -d | grep -A40 "FATAL EXCEPTION" | head -120
adb shell pidof com.kitzurim.app || echo "APP NOT RUNNING"
exit 0

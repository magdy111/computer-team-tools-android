#!/usr/bin/env bash
# Runs inside reactivecircus/android-emulator-runner, after the emulator has booted.
# Everything is logged to ci-gate/run.log so a failure is readable from the committed artifacts,
# and no command is allowed to abort the run: we always want whatever screenshots we did get.
set +e
mkdir -p ci-gate
LOG=ci-gate/run.log

say() { echo "### $*" >> "$LOG"; }
run() { say "$*"; "$@" >> "$LOG" 2>&1; local rc=$?; say "exit=$rc :: $*"; return $rc; }

PKG=com.matbo.imeilog
ACT=$PKG/com.matbo.imeilog.web.WebShellActivity
say "start $(date -u) pwd=$(pwd)"
run adb devices
run adb shell getprop ro.build.version.sdk

tap_text() {
  adb shell uiautomator dump /sdcard/d.xml >/dev/null 2>&1
  adb pull /sdcard/d.xml /tmp/d.xml >/dev/null 2>&1
  awk -v want="$1" '
    {
      while (match($0, /text="[^"]*"[^>]*bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"/)) {
        seg = substr($0, RSTART, RLENGTH)
        $0 = substr($0, RSTART + RLENGTH)
        t = seg; sub(/^text="/, "", t); sub(/".*/, "", t)
        if (t == want) {
          b = seg; sub(/.*bounds="/, "", b); sub(/".*/, "", b)
          gsub(/\]\[/, ",", b); gsub(/[\[\]]/, "", b); split(b, n, ",")
          print int((n[1] + n[3]) / 2), int((n[2] + n[4]) / 2)
          exit
        }
      }
    }' /tmp/d.xml
}

say "installing the published APK"
run adb install -r gate-assets/DeviceLog-1.7.37.apk
say "package present: $(adb shell pm list packages | grep -c "$PKG")"

run adb shell appops set "$PKG" REQUEST_INSTALL_PACKAGES allow

say "first launch so the app creates its data directory"
run adb shell am start -n "$ACT"
sleep 8
run adb shell am force-stop "$PKG"

say "writing the cached manifest with minVersion 70 and the setup-done flag"
run adb root
adb wait-for-device
run adb shell "mkdir -p /data/data/$PKG/shared_prefs"
for f in update_gate setup; do
  run adb push "gate-assets/$f.xml" "/data/local/tmp/$f.xml"
  run adb shell "cat /data/local/tmp/$f.xml > /data/data/$PKG/shared_prefs/$f.xml"
  run adb shell "chown \$(stat -c %u:%g /data/data/$PKG) /data/data/$PKG/shared_prefs/$f.xml"
  run adb shell "chmod 660 /data/data/$PKG/shared_prefs/$f.xml"
done
run adb shell "restorecon -R /data/data/$PKG/shared_prefs"
{ echo "--- update_gate.xml"; adb shell "cat /data/data/$PKG/shared_prefs/update_gate.xml"
  echo "--- setup.xml"; adb shell "cat /data/data/$PKG/shared_prefs/setup.xml"; } > ci-gate/prefs-on-device.txt 2>&1

say "going offline"
run adb shell 'cmd connectivity airplane-mode enable'
run adb shell 'svc wifi disable'
run adb shell 'svc data disable'
sleep 3

say "launching the app; the gate should come from the cached manifest"
run adb shell am start -n "$ACT"
sleep 12
adb exec-out screencap -p > ci-gate/1-gate.png
adb shell uiautomator dump /sdcard/g1.xml >/dev/null 2>&1
adb pull /sdcard/g1.xml ci-gate/1-gate.xml >/dev/null 2>&1
say "shot 1 bytes: $(stat -c%s ci-gate/1-gate.png 2>/dev/null)"
say "focus: $(adb shell dumpsys window 2>/dev/null | grep -m1 -E 'mCurrentFocus|mFocusedApp')"

set -- $(tap_text 'حدّث دلوقتي')
say "update button at: ${1:-none} ${2:-none}"
if [ -n "$1" ]; then adb shell input tap "$1" "$2"; fi
sleep 15
adb exec-out screencap -p > ci-gate/2-update-failed.png
adb shell uiautomator dump /sdcard/g2.xml >/dev/null 2>&1
adb pull /sdcard/g2.xml ci-gate/2-update-failed.xml >/dev/null 2>&1
say "shot 2 bytes: $(stat -c%s ci-gate/2-update-failed.png 2>/dev/null)"
say "focus: $(adb shell dumpsys window 2>/dev/null | grep -m1 -E 'mCurrentFocus|mFocusedApp')"

set -- $(tap_text 'جرّب تاني')
say "retry button at: ${1:-none} ${2:-none}"
if [ -n "$1" ]; then adb shell input tap "$1" "$2"; fi
sleep 15
adb exec-out screencap -p > ci-gate/3-retry.png
adb shell uiautomator dump /sdcard/g3.xml >/dev/null 2>&1
adb pull /sdcard/g3.xml ci-gate/3-retry.xml >/dev/null 2>&1
say "shot 3 bytes: $(stat -c%s ci-gate/3-retry.png 2>/dev/null)"
say "focus: $(adb shell dumpsys window 2>/dev/null | grep -m1 -E 'mCurrentFocus|mFocusedApp')"

adb shell "cat /data/data/$PKG/files/events.log" > ci-gate/app-events.log 2>&1
adb shell dumpsys activity activities > ci-gate/activity.txt 2>&1
adb logcat -d -v time > ci-gate/logcat.txt 2>&1
say "done $(date -u)"
ls -la ci-gate >> "$LOG" 2>&1
exit 0

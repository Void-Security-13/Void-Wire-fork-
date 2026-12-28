#!/bin/sh
# Installs the APK on the emulator, opens it twice and fails on any crash.
# -g grants the permissions up front: an open permission dialog would otherwise
# come back after force-stop instead of the app, which looks like a crash.
adb install -g "$1" || exit 1
adb logcat -c
for round in 1 2; do
  adb shell am start -W -n com.voidwire.app/com.wireguard.android.activity.MainActivity
  sleep 25
  if adb logcat -d | grep -q 'FATAL EXCEPTION' || ! adb shell pidof com.voidwire.app >/dev/null; then
    echo "::error::The app crashed on start"
    adb logcat -d | grep -A40 'FATAL EXCEPTION' | head -80
    exit 1
  fi
  if [ "$round" = 2 ]; then
    # Open the menu and keep pictures of both screens to look at.
    mkdir -p shots
    adb exec-out screencap -p > shots/main.png
    density=$(adb shell wm density | tail -1 | tr -dc '0-9')
    adb shell input tap $((28 * density / 160)) $((52 * density / 160))
    sleep 5
    adb exec-out screencap -p > shots/menu.png
    if adb logcat -d | grep -q 'FATAL EXCEPTION'; then
      echo "::error::The menu crashed"
      adb logcat -d | grep -A40 'FATAL EXCEPTION' | head -80
      exit 1
    fi
  fi
  adb shell am force-stop com.voidwire.app
done

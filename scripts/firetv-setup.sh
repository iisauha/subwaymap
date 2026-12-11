#!/bin/zsh
# One-time Fire TV setup for the Kew Transit board, over wireless adb.
#   ./scripts/firetv-setup.sh          apply
#   ./scripts/firetv-setup.sh undo     turn the Amazon extras back on, restore idle sleep
# Needs: Fire TV > Settings > My Fire TV > Developer options > ADB debugging ON.
set -e
export ANDROID_SERIAL=${ANDROID_SERIAL:-192.168.1.14:5555}
adb connect $ANDROID_SERIAL >/dev/null

# Amazon extras that only add ads, previews, shopping and tutorials to the home screen, plus the
# "Are you still watching?" prompt. Nothing the system, updates, Appstore, Alexa or remote need.
# (com.amazon.ftvads.deeplinking is protected by Fire OS and can't be disabled.)
EXTRAS=(
  com.amazon.stillwatching.activity com.amazon.sneakpeek com.amazon.shoptv.client
  com.amazon.shoptv.firetv.client com.amazon.kso.blackbird com.amazon.media.recommendations
  com.amazon.tv.easyupgrade com.amazon.minitv.android.app com.amazon.gamehub
  com.amazon.tv.releasenotes com.amazon.storm.lightning.tutorial com.amazon.tmm.tutorial
  com.amazon.bueller.photos com.amazon.tv.acr
)

if [[ $1 == undo ]]; then
  for p in $EXTRAS; do adb shell pm enable $p; done
  adb shell settings put secure sleep_timeout 1200000
  adb shell settings put global stay_on_while_plugged_in 0
  exit 0
fi

# Lets the board keep its watchdog (accessibility service) switched on and reconnect it.
adb shell pm grant com.isaiah.kewtransit android.permission.WRITE_SECURE_SETTINGS
adb shell settings put secure enabled_accessibility_services com.isaiah.kewtransit/com.isaiah.kewtransit.StartupService
adb shell settings put secure accessibility_enabled 1
# Never idle-sleep; stay awake while powered.
adb shell settings put secure sleep_timeout 2147460000
adb shell settings put system screen_off_timeout 2147460000
adb shell settings put secure screensaver_enabled 0
adb shell settings put global stay_on_while_plugged_in 7
for p in $EXTRAS; do adb shell pm disable-user --user 0 $p; done

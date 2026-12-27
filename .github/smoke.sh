#!/bin/bash
# Installs the APK on an emulator, downloads real links through the share sheet target and runs every tool.
mkdir -p smoke; P=com.matan.tfos; HERE=$(dirname "$0")
adb install apks/app-x86_64-release.apk || exit 1
adb shell pm grant $P android.permission.POST_NOTIFICATIONS
adb shell settings put global hide_error_dialogs 1
# The emulator's own home screen sometimes hangs and covers the app with a dialog
adb shell pm disable-user --user 0 com.google.android.apps.nexuslauncher; sleep 5
adb logcat -G 8M; adb logcat -c
shot(){ adb exec-out screencap -p > smoke/$1.png; }
logs(){ adb logcat -d -s TFOS:V AndroidRuntime:E; }
tap(){ python3 $HERE/tap.py "$@"; }
tab(){ adb shell am start -n $P/.MainActivity --ei tab $1 >/dev/null; sleep 3; }
quick(){ adb shell "am start -f 0x18000000 -n $P/.QuickShareActivity -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT '$1'" 2>&1 | grep -vi "^Starting" ; }
settle(){ for i in $(seq 1 18); do [ "$(logs | grep -cE 'DONE|failed http|TFOS *: tool')" -ge $1 ] && return; sleep 5; done; echo "TIMEOUT waiting for $1"; }
adb shell am start -W -n $P/.MainActivity; sleep 25; shot 1-home
# The sign-in pages must really draw, not stay an empty dark window
adb root >/dev/null; sleep 4; adb wait-for-device; adb shell cmd uimode night yes; sleep 2
for s in FACEBOOK INSTAGRAM; do   # the first one is covered by the restarting home screen
  adb shell am force-stop $P; sleep 2
  adb shell am start -n $P/.LoginActivity --es site $s >/dev/null; sleep 25; shot "1-login-$s"
  adb shell uiautomator dump /sdcard/l.xml >/dev/null; adb exec-out cat /sdcard/l.xml > smoke/login-$s.xml
  echo "$s fields: $(grep -o 'class="android.widget.EditText"' smoke/login-$s.xml | wc -l)" | tee -a smoke/login.txt
done
adb shell am force-stop $P; sleep 1; tab 0; sleep 8
# Four shares in a row, as when tapping quickly
quick "https://www.instagram.com/reel/Chunk8-jurw/"
quick "https://www.tiktok.com/@scout2015/video/6718335390845095173"
quick "https://www.facebook.com/reel/1195289147628387"
quick "https://x.com/historyinmemes/status/1790637656616943991"
tab 1; sleep 3; shot 2-running
echo "shares received: $(logs | grep -c SHARE)"
settle 4; sleep 2; shot 3-library
if ! logs | grep -q "DONE download https://x.com"; then logs | cut -c1-200 | tee smoke/log.txt; echo "downloads failed"; exit 1; fi
# Reel player: open the newest, scroll to the next, pause, go back
tab 1; tap "Historic Vids*"; sleep 2; shot 4a-reel
adb shell input swipe 540 1700 540 600 200; sleep 4; shot 4b-reel-next
adb shell input tap 540 700; sleep 1; shot 4c-reel-paused; adb shell input keyevent 4; sleep 1
# Mark two and delete them from the gallery
tap "סימון"; tap "Scramble*"; tap "When your*"; shot 4d-marked
tap "מחק מסומנים"; shot 4e-confirm; tap "מחק מהגלריה"; sleep 2; shot 4f-deleted
[ "$(adb shell content query --uri content://media/external/video/media --projection _id | grep -c Row)" -eq 2 ] || { echo "multi-delete failed"; BAD=1; }

if [ -n "$TOOLS" ]; then
# Choose-quality share
adb shell "am start -n $P/.MainActivity -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT 'https://www.facebook.com/cnn/videos/10155529876156509/'" >/dev/null
sleep 30; shot 4-preview
# Cut on the picture: drag the start handle, then scrub and mark the end
base=$(logs | grep -cE 'DONE|failed http|TFOS *: tool')
tab 1; tap "עוד"; shot 5-actions; tap "חתוך, דחוס או המר"; sleep 6; shot 6a-opened
tap "ציר הזמן" 0 0.03 0.3; shot 6b-start-dragged
tap "ציר הזמן" 0 0.5 0.7; tap "סוף כאן"; shot 6c-end-marked
adb shell input swipe 500 1900 500 900; sleep 1; shot 6d-bottom; tap "חתוך ושמור*"; settle $((base+1))
n=1
for t in "דחיסה לוואטסאפ" "MP3" "GIF"; do
  n=$((n+1)); tab 1; tap "עוד" $((n-1)); tap "חתוך, דחוס או המר"; sleep 3; adb shell input swipe 500 1900 500 900; sleep 1; tap "$t"; [ "$t" = "דחיסה לוואטסאפ" ] && { adb shell input swipe 500 900 500 1900; sleep 1; tap "ציר הזמן" 0 0.03 0.3; }
  adb shell input swipe 500 1900 500 900; sleep 1
  case $t in MP3) tap "שמור MP3*";; GIF) tap "צור GIF*";; *) tap "דחוס ושמור*";; esac; settle $((base+n))
done
tab 1; shot 7-after-tools
[ "$(logs | grep -cE 'DONE (trim|compress|mp3|gif)')" -eq 4 ] || { echo "tools failed"; BAD=1; }
fi
tab 3; shot 8-settings
# An update must install over the existing app and keep its library
adb install -r apks/app-x86_64-release.apk && adb shell am start -W -n $P/.MainActivity --ei tab 1 >/dev/null; sleep 6; shot 9-after-update
logs | tee smoke/log.txt
for k in video audio images; do adb shell content query --uri content://media/external/$k/media --projection _display_name:_size:mime_type:duration; done | tee smoke/media.txt
if logs | grep -q "Process: $P"; then echo "app crashed"; exit 1; fi
[ -z "$BAD" ] || exit 1
[ "$(logs | grep -c 'DONE download')" -ge 2 ] || { echo "downloads failed"; exit 1; }

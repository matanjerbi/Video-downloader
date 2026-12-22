#!/bin/bash
# Installs the APK on an emulator, downloads real links and runs every tool through the UI's own queue.
mkdir -p smoke; P=com.matan.tfos
adb install apks/app-x86_64-release.apk || exit 1
adb shell pm grant $P android.permission.POST_NOTIFICATIONS
adb logcat -c
shot(){ adb exec-out screencap -p > smoke/$1.png; }
logs(){ adb logcat -d -s TFOS:V AndroidRuntime:E; }
quick(){ adb shell am start -n $P/.QuickShareActivity -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "$1" >/dev/null; }
adb shell am start -W -n $P/.MainActivity; sleep 25; shot 1-home
adb shell am start -n $P/.MainActivity -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "https://archive.org/details/BigBuckBunny_124" >/dev/null
sleep 45; shot 2-preview
quick "https://raw.githubusercontent.com/mdn/learning-area/main/html/multimedia-and-embedding/video-and-audio-content/rabbit320.mp4"
for u in https://www.tiktok.com/@scout2015/video/6718335390845095173 https://www.instagram.com/reel/Chunk8-jurw/ "https://www.facebook.com/radiokicksfm/videos/3676516585958356/" "https://www.youtube.com/watch?v=BaW_jenozKc"; do quick "$u"; done
adb shell am start -n $P/.MainActivity --ei tab 1 >/dev/null; sleep 8; shot 3-running
for i in $(seq 1 40); do [ "$(logs | grep -cE 'DONE|failed http')" -ge 5 ] && break; sleep 6; done
shot 4-library
adb shell am start -n $P/.MainActivity --ei tab 2 >/dev/null; sleep 3; shot 5-tools
adb shell am start -n $P/.MainActivity --ei tab 3 >/dev/null; sleep 3; shot 6-settings
logs | tee smoke/log.txt
adb shell content query --uri content://media/external/video/media --projection _display_name:_size:duration:width:height
if logs | grep -q "FATAL EXCEPTION"; then exit 1; fi
logs | grep -q "DONE download" || { echo "nothing was downloaded"; exit 1; }

#!/usr/bin/env bash
set -uo pipefail
mkdir -p shots
export PATH=$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH
avd=$(ls -d "$ANDROID_HOME"/cmdline-tools/*/bin/avdmanager | tail -1)
export ANDROID_AVD_HOME=$HOME/.android/avd; mkdir -p "$ANDROID_AVD_HOME"
echo no | "$avd" create avd -n t -k "system-images;android-34;google_apis;x86_64" -d pixel_6 --force
emulator -avd t -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot -memory 4096 > shots/emulator.log 2>&1 &
timeout 90 adb wait-for-device || { cat shots/emulator.log; ls -la "$ANDROID_AVD_HOME"; exit 1; }
for _ in $(seq 60); do [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; sleep 4; done
adb root; sleep 4; timeout 60 adb wait-for-device; date
apk=$(find android/app/build/outputs/apk/debug -name '*.apk' | head -1)
adb install -r -g "$apk"
pkg=io.github.movieboxtui.android.debug
ffmpeg -loglevel error -f lavfi -i testsrc2=size=1280x720:rate=30 -f lavfi -i sine=440 -t 120 -c:v libx264 -profile:v baseline -pix_fmt yuv420p -c:a aac clip.mp4
adb push clip.mp4 /data/local/tmp/clip.mp4; adb shell chmod 644 /data/local/tmp/clip.mp4
adb shell "mkdir -p /data/data/$pkg/files && cp /data/local/tmp/clip.mp4 /data/data/$pkg/files/ && chmod 666 /data/data/$pkg/files/clip.mp4 && chown -R \$(stat -c %u:%g /data/data/$pkg) /data/data/$pkg/files && restorecon -R /data/data/$pkg/files"
n=0
shot() { n=$((n+1)); local f; f=$(printf 'shots/%02d-%s' $n "$1"); adb exec-out screencap -p > "$f.png"
  timeout 12 adb shell uiautomator dump /sdcard/u.xml > /dev/null 2>&1; adb pull /sdcard/u.xml "$f.xml" > /dev/null 2>&1
  echo "$1: $(adb shell dumpsys window displays | grep -o 'cur=[0-9x]*' | head -1) $(adb shell dumpsys activity activities | grep -m1 -o 'ResumedActivity.*')"; }
tap() { # by content-desc or text
  timeout 12 adb shell uiautomator dump /sdcard/u.xml > /dev/null 2>&1; adb pull /sdcard/u.xml u.xml > /dev/null 2>&1
  xy=$(python3 - "$1" <<'P'
import re,sys
s=open('u.xml').read()
for m in re.finditer(r'<node [^>]*>',s):
    t=m[0]
    if f'content-desc="{sys.argv[1]}"' in t or f'text="{sys.argv[1]}"' in t:
        a=list(map(int,re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',t).groups())); print((a[0]+a[2])//2,(a[1]+a[3])//2); break
P
)
  echo "tap '$1' -> ${xy:-not found}"; [ -n "$xy" ] && adb shell input tap $xy; }
open_player() { adb shell "am start -n $pkg/io.github.movieboxtui.android.player.PlayerActivity --es playback_request '$1'"; }
adb shell settings put system accelerometer_rotation 1
adb logcat -c
adb shell am start -n $pkg/io.github.movieboxtui.android.MainActivity; sleep 20; shot home
open_player "{\"kind\":\"LOCAL\",\"title\":\"Avengers: Endgame\",\"localUri\":\"/data/data/$pkg/files/clip.mp4\"}"
sleep 10; shot portrait; sleep 12; shot portrait-page
adb shell input swipe 540 1900 540 900 400; sleep 3; shot page-scrolled
adb shell input swipe 540 900 540 2100 300; sleep 1
adb shell input tap 540 420; sleep 1; shot controls
tap "More options"; sleep 2; shot menu; adb shell input keyevent BACK; sleep 1
adb shell input tap 540 420; sleep 1; tap "Enter fullscreen"; sleep 3; shot fullscreen
adb shell input tap 1200 540; sleep 1; shot fullscreen-controls
adb shell input swipe 900 540 1500 540 600; sleep 1; shot after-scrub
adb shell input keyevent BACK; sleep 3; shot back-to-portrait
adb emu sensor set acceleration 9.81:0:0; sleep 4; shot phone-sideways
adb emu sensor set acceleration 0:9.81:0; sleep 4; shot phone-upright
adb shell input swipe 540 520 540 200 200; sleep 3; shot swipe-up-fullscreen
adb shell input keyevent BACK; sleep 3
adb shell input keyevent HOME; sleep 3; shot pip
open_player "{\"kind\":\"LOCAL\",\"title\":\"Breaking Bad\",\"localUri\":\"/data/data/$pkg/files/clip.mp4\"}"; sleep 6
for _ in 1 2 3 4 5 6 7 8 9 10 11 12 13; do adb shell input tap 950 420; adb shell input tap 950 420; sleep 0.2; done; sleep 12; shot end-card
adb logcat -d > shots/logcat.txt
grep -n "FATAL EXCEPTION" -A25 shots/logcat.txt | head -60

for x in shots/*.xml; do echo "== $x"; grep -o '\(text\|content-desc\)="[^"]\+"' "$x" | cut -d'"' -f2 | paste -sd'|' | cut -c1-900; done
rm -f clip.mp4
ffmpeg -loglevel error -y -pattern_type glob -i 'shots/*.png' -vf "scale='if(gt(a,1),640,300)':-2" -q:v 6 shots/s%02d.jpg
for j in shots/s*.jpg; do echo "@@$(basename $j) $(base64 -w0 $j)"; done

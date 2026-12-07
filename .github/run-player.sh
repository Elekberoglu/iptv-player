#!/bin/bash
# Emulyatorda tətbiqi açır, pleyeri işə salır və çökmə varsa onu GitHub annotasiyası kimi yazır
set -x
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb logcat -c
adb shell am start -W -n az.iptv.player/.MainActivity
sleep 10
adb shell "am start -W -n az.iptv.player/.PlayerActivity --ei index 0 --es list '[{\"url\":\"https://tv-trtbelgesel-dai.medya.trt.com.tr/master.m3u8\",\"name\":\"TRT Belgesel\"}]'"
sleep 15
adb shell dumpsys activity activities | grep -E "mResumedActivity|topResumedActivity" | head -3 > result.txt
echo "----- CRASH -----" >> result.txt
adb logcat -d -b crash >> result.txt
adb logcat -d | grep -E " E AndroidRuntime| E ExoPlayer| E Cast" | head -60 >> result.txt
cat result.txt
python3 -c "
import sys
t=open('result.txt').read()[:30000]
print('::error title=player-test::' + t.replace('%','%25').replace('\r','').replace('\n','%0A'))
"

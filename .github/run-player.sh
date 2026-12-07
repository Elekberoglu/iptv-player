#!/bin/bash
# Emulyatorda tətbiqi açır, pleyeri işə salır və çökmə varsa onu GitHub annotasiyası kimi yazır
set -x
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb logcat -c
adb shell am start -W -n az.iptv.player/.MainActivity
sleep 10
adb shell "am start -W -n az.iptv.player/.PlayerActivity --ei index 0 --es list '[{\"url\":\"https://tv-trtbelgesel-dai.medya.trt.com.tr/master.m3u8\",\"name\":\"TRT Belgesel\"}]'"
sleep 15
adb shell dumpsys activity activities | grep -E "topResumedActivity" | head -1 > result.txt
# əsl yol: WebView-dəki JS körpüsü ilə 600 kanallıq siyahı göndər (tətbiqdə kanala basmaq kimi)
adb shell am force-stop az.iptv.player
adb logcat -c
adb shell am start -W -n az.iptv.player/.MainActivity
sleep 12
adb forward tcp:9222 localabstract:webview_devtools_remote_$(adb shell pidof az.iptv.player | tr -d '\r')
curl -s http://127.0.0.1:9222/json > tabs.json; cat tabs.json
python3 .github/cdp.py || echo "cdp failed"
sleep 15
adb shell dumpsys activity activities | grep -E "topResumedActivity" | head -1 >> result.txt
echo "----- CRASH -----" >> result.txt
adb logcat -d -b crash >> result.txt
adb logcat -d | grep -iE "AndroidRuntime|FATAL|cast|mediarouter|az.iptv" | grep -v ExoPlayerImpl | head -80 >> result.txt
cat result.txt
python3 -c "
import sys
t=open('result.txt').read()[:30000]
import os
print('::error title=player-test-api'+os.environ.get('API','')+'::' + t.replace('%','%25').replace('\r','').replace('\n','%0A'))
"

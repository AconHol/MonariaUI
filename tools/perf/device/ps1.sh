# Real transition, fake build (no harness needed): cold start, then tap the 搜索 tab; method trace + framestats.
P=ink.music.fake
am force-stop $P
am start -W -n $P/ink.music.MainActivity >/dev/null
sleep 10
dumpsys gfxinfo $P reset >/dev/null
am profile start --sampling 500 $P /data/local/tmp/ps1.trace
sleep 0.5
input tap 450 1701
sleep 6
am profile stop $P; sleep 2
dumpsys gfxinfo $P framestats > /data/local/tmp/ps1f.txt
screencap -p /data/local/tmp/ps1.png
chmod 644 /data/local/tmp/ps1.trace /data/local/tmp/ps1f.txt /data/local/tmp/ps1.png

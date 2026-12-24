# Comments loading, fake build: cold start (a track is already queued), open the player, tap the comments button.
# pc0.png = the player before, pc1.png = the comments page after; framestats cover the 7 s after the tap.
P=ink.music.fake
am force-stop $P; am start -W -n $P/ink.music.MainActivity >/dev/null; sleep 9
input tap 300 1572; sleep 3
screencap -p /data/local/tmp/pc0.png
dumpsys gfxinfo $P reset >/dev/null
input tap 354 1650; sleep 7
dumpsys gfxinfo $P framestats > /data/local/tmp/pcf.txt
screencap -p /data/local/tmp/pc1.png
chmod 644 /data/local/tmp/pc0.png /data/local/tmp/pc1.png /data/local/tmp/pcf.txt

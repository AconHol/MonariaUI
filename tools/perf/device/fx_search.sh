# Needs the fake build WITH morph-harness.patch. Holds every ink morph at t = 0.45 on the search tab and, for each
# drawing mode (perf.txt "bits t": 0 normal, 1 blur only, 2 shader only, 4 no effect, 0 again as a control),
# takes a screenshot and 5 s of framestats. t is set BEFORE the page opens: a layer that has already settled never
# reads the debug t again and stays whole.
P=ink.music.fake
D=/sdcard/Android/data/$P/files
mkdir -p $D; echo 0 > $D/perf.txt
settings put global animator_duration_scale 1
am force-stop $P; am start -W -n $P/ink.music.MainActivity >/dev/null; sleep 8
echo "0 0.45" > $D/perf.txt; sleep 1; input tap 450 1701; sleep 5
i=0
for B in 0 1 2 4 0; do
  i=$((i+1))
  echo "$B 0.45" > $D/perf.txt; sleep 2
  screencap -p /data/local/tmp/xs_${i}_$B.png
  dumpsys gfxinfo $P reset >/dev/null; sleep 5
  dumpsys gfxinfo $P framestats > /data/local/tmp/xsf_${i}_$B.txt
done
rm -f $D/perf.txt
chmod 644 /data/local/tmp/xs_* /data/local/tmp/xsf_*

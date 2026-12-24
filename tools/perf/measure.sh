#!/bin/bash
# measure.sh fx|search|comments|comments-noeffect [outdir]
# Runs a device/ script on Waydroid, pulls its files into outdir, deletes them on the device and prints a summary.
#   fx                 fixed-t drawing modes on the search tab (needs the harness build; see README)  -> fxcmp.py
#   search             real change to the 搜索 tab, with a method trace (ps1.trace; read it with mtrace.py) -> frames.py
#   comments           comments loading -> frames.py
#   comments-noeffect  the same with every morph effect off (needs the harness build): what the effects cost
T=$(cd "$(dirname "$0")" && pwd)
OUT=${2:-${PERF_OUT:-${TMPDIR:-/tmp}/ink-perf}/$1-$(date +%m%d-%H%M%S)}
D=/sdcard/Android/data/ink.music.fake/files
case "$1" in
  fx) S=$T/device/fx_search.sh; F="xs_1_0.png xs_2_1.png xs_3_2.png xs_4_4.png xs_5_0.png xsf_1_0.txt xsf_2_1.txt xsf_3_2.txt xsf_4_4.txt xsf_5_0.txt" ;;
  search) S=$T/device/ps1.sh; F="ps1.trace ps1f.txt ps1.png" ;;
  comments) S=$T/device/pc.sh; F="pc0.png pc1.png pcf.txt" ;;
  comments-noeffect)
    S=$(mktemp); F="pc0.png pc1.png pcf.txt"
    sed "s#^input tap 354 1650; sleep 7\$#mkdir -p $D; echo 4 > $D/perf.txt; sleep 1; input tap 354 1650; sleep 7#" "$T/device/pc.sh" > "$S"
    echo "rm -f $D/perf.txt" >> "$S" ;;
  *) sed -n 2,8p "$0"; exit 2 ;;
esac
mkdir -p "$OUT" || exit 1
timeout 300 bash "$T/wd.sh" run "$S" >/dev/null 2>&1
[ "$1" = comments-noeffect ] && rm -f "$S"
for f in $F; do bash "$T/wd.sh" pull "$f" "$OUT/$f"; done
bash "$T/wd.sh" sh "cd /data/local/tmp && rm -f $F"
echo "files in $OUT"
case "$1" in
  fx) python3 "$T/fxcmp.py" "$OUT" ;;
  *) python3 "$T/frames.py" --heavy "$OUT"/*f.txt ;;
esac

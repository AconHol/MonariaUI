#!/bin/bash
# mont.sh out.png cols tile_width files...: a contact sheet of images (ffmpeg xstack), gray fill
out=$1; cols=$2; tile=$3; shift 3
ffmpeg -loglevel error -y $(for f in "$@"; do echo -i $f; done) -filter_complex "$(i=0; for f in "$@"; do echo -n "[$i:v]scale=$tile:-1[v$i];"; i=$((i+1)); done; for j in $(seq 0 $(($#-1))); do echo -n "[v$j]"; done; echo -n "xstack=inputs=$#:layout=$(python3 -c "
import sys;n=$#;c=$cols
print('|'.join(f\"{'+'.join(['w0']*(i%c)) or 0}_{'+'.join(['h0']*(i//c)) or 0}\" for i in range(n)))"):fill=gray")" $out

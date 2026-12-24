#!/bin/bash
# Waydroid on VM103 ("ssh arch"), shared with other projects; see README.md for the rules.
#   wd.sh install <apk>          install or replace an APK
#   wd.sh sh '<cmd>'             a short shell command inside Android (no single quotes or parentheses in it: use run)
#   wd.sh run <local script>     copy a script to the device and run it with sh
#   wd.sh pull <name> <local>    copy /data/local/tmp/<name> here (chmod 644 it on the device first)
H=${WD_HOST:-arch}
DATA=${WD_DATA:-/home/aconhol/.local/share/waydroid/data}
case "$1" in
  install) scp -q "$2" "$H:/tmp/ink.apk" && ssh "$H" "sudo -n cp /tmp/ink.apk $DATA/local/tmp/ink.apk && sudo -n waydroid shell -- sh -c \"chmod 644 /data/local/tmp/ink.apk; pm install -r /data/local/tmp/ink.apk; rm -f /data/local/tmp/ink.apk\"; rm -f /tmp/ink.apk" ;;
  sh) ssh "$H" "sudo -n waydroid shell -- sh -c '$2'" ;;
  run) scp -q "$2" "$H:/tmp/wd-run.sh" && ssh "$H" "sudo -n cp /tmp/wd-run.sh $DATA/local/tmp/run.sh && sudo -n waydroid shell -- sh /data/local/tmp/run.sh; sudo -n rm -f $DATA/local/tmp/run.sh /tmp/wd-run.sh" ;;
  pull) ssh "$H" "sudo -n cat $DATA/local/tmp/$2" > "$3" ;;
  *) sed -n 2,6p "$0"; exit 2 ;;
esac

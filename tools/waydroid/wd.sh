#!/usr/bin/env bash
# 共享 Waydroid，仅操作 ink.music / ink.music.fake。每次输入前用
# dumpsys activity activities | grep topResumedActivity 确认目标在前台。
# 不点应用外，不从根页返回，不移动或关闭用户的桌面歌词（约 y=215–292）。
# 不停止其他应用，不关闭安装验证，不改 SYSTEM_ALERT_WINDOW，不碰 promo.txt。
# 不登录，不读 netease_session.preferences_pb，仅少量匿名只读请求。
# 设备临时文件限 /data/local/tmp/cz_*，用完即删。debug.ink.legacy_screen 保持空。
# 收尾恢复 900x1800、320 dpi、动画缩放 1、无边框关、暂停、原队列、退出登录，
# 删除本次创建的测试账号、歌单、音源及临时文件。安装约需十分钟。
set -euo pipefail
fail() { echo "$*" >&2; exit 1; }
[[ $# -ge 2 ]] || fail '用法 wd.sh install APK | sh 命令 | run 本地脚本 | pull cz_文件名 本地文件 | push 本地文件 cz_文件名'
device() {
  local quoted
  printf -v quoted '%q' "$1"
  ssh -F "$HOME/.ssh/config" -o BatchMode=yes arch "sudo -n waydroid shell -- sh -c $quoted"
}
valid() { [[ $1 =~ ^cz_[a-zA-Z0-9_.-]+$ ]] || fail '仅允许 cz_ 文件名'; }
data=/home/aconhol/.local/share/waydroid/data/local/tmp
push_file() {
  valid "$2"
  [[ -f $1 ]] || fail '找不到本地文件'
  ssh -F "$HOME/.ssh/config" -o BatchMode=yes arch "sudo -n sh -c 'set -Ce; cat >$data/$2; chmod 644 $data/$2'" < "$1"
}
case "$1" in
  sh) device "$2" ;;
  push) push_file "$2" "$3" ;;
  pull)
    valid "$2"
    ssh -F "$HOME/.ssh/config" -o BatchMode=yes arch "sudo -n cat $data/$2" > "$3"
    ;;
  install|run)
    name=cz_${RANDOM}_$$_${RANDOM}
    if [[ $1 == install ]]; then
      bt=$(find "$HOME/Android/sdk/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)
      info=$("$bt/aapt2" dump badging "$2" | sed -n '1p')
      [[ $info =~ ^package:\ name=\'ink\.music(\.local)?(\.fake)?\'\  ]] || fail '包名不符'
      name+=.apk
      cmd="pm install -r /data/local/tmp/$name"
    else
      name+=.sh
      cmd="sh /data/local/tmp/$name"
    fi
    trap 'device "rm -f /data/local/tmp/$name"' EXIT
    push_file "$2" "$name"
    if [[ $1 == install ]]; then
      output=$(device "$cmd") || fail "安装失败 $output"
      printf '%s\n' "$output"
      grep -qw Success <<< "$output" || fail '安装未成功'
    else
      device "$cmd"
    fi
    ;;
  *) fail '未知操作' ;;
esac

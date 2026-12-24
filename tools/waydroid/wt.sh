#!/usr/bin/env bash
# 共享 Waydroid，仅操作 ink.music / ink.music.fake。每次输入前用
# dumpsys activity activities | grep topResumedActivity 确认目标在前台。
# 不点应用外，不从根页返回，不移动或关闭用户的桌面歌词（每次输入前读它的实际位置，
# 四周留 8 像素；读不到时一律拒绝）。
# 不停止其他应用，不关闭安装验证，不改 SYSTEM_ALERT_WINDOW，不碰 promo.txt。
# 不登录，不读 netease_session.preferences_pb，仅少量匿名只读请求。
# 设备临时文件限 /data/local/tmp/cz_*，用完即删。debug.ink.legacy_screen 保持空。
# 收尾恢复 900x1800、320 dpi、动画缩放 1、无边框关、暂停、原队列、退出登录，
# 删除本次创建的测试账号、歌单、音源及临时文件。安装约需十分钟。
set -euo pipefail
wd() { bash "$(dirname "$0")/wd.sh" "$@"; }
pkg=${PKG:-ink.music.local}
[[ $pkg =~ ^ink\.music(\.local)?(\.fake)?$ ]] || exit 2
top='dumpsys activity activities 2>/dev/null | grep topResumedActivity'
guard="case \"\$($top)\" in *' $pkg/'*) ;; *) echo '应用不在前台，拒绝操作' >&2; exit 1;; esac"
number() { [[ $1 =~ ^[0-9]{1,5}$ ]] || exit 2; }
# 桌面歌词窗口的实际位置，每行“左 上 右 下”；没有这种窗口时为“无”，读不懂时报错
lyric_frames() {
  python3 -c '
import re, sys
windows = re.split(r"(?m)^  Window #", sys.stdin.read())[1:]
if not windows: sys.exit("读不到窗口信息")
own = [w for w in windows if re.match(r"\d+ Window\{\w+ u\d+ ink\.music(\.fake)?\}:", w) and "ty=APPLICATION_OVERLAY" in w]
for w in own:
    f = re.search(r" frame=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", w)
    if not f: sys.exit("读不到桌面歌词的位置")
    print(*f.groups())
if not own: print("无")'
}
frames=
# 从 (x1,y1) 到 (x2,y2) 的范围不得碰到桌面歌词
clear_of_lyrics() {
  local a b c d l t r u
  for a in "$@"; do number "$a"; done
  a=$((10#$1 < 10#$3 ? 10#$1 : 10#$3)); c=$((10#$1 < 10#$3 ? 10#$3 : 10#$1))
  b=$((10#$2 < 10#$4 ? 10#$2 : 10#$4)); d=$((10#$2 < 10#$4 ? 10#$4 : 10#$2))
  [[ -n $frames ]] || frames=$(wd sh 'dumpsys window windows' | lyric_frames)
  [[ -n $frames ]] || { echo '读不到桌面歌词的位置，拒绝操作' >&2; exit 2; }
  [[ $frames != 无 ]] || return 0
  while read -r l t r u; do
    ((c < l - 8 || a > r + 8 || d < t - 8 || b > u + 8)) || { echo "桌面歌词保护区 $l,$t–$r,$u" >&2; exit 2; }
  done <<<"$frames"
}
case "${1:-}" in
  check) frames=$(lyric_frames <"$2"); clear_of_lyrics "$3" "$4" "${5:-$3}" "${6:-$4}"; echo 可以; exit ;;   # 离线试守卫，不碰设备
  top) wd sh "$top"; exit ;;
  shot)
    name=cz_shot_$$_$RANDOM.png
    trap 'wd sh "rm -f /data/local/tmp/$name"' EXIT
    wd sh "$guard; screencap -p /data/local/tmp/$name"
    wd pull "$name" "$2"
    test -s "$2"
    exit ;;
  tap) clear_of_lyrics "$2" "$3" "$2" "$3"; action="tap $2 $3"; wait=${4:-1.2} ;;
  swipe)
    clear_of_lyrics "$2" "$3" "$4" "$5"; number "${6:-400}"
    action="swipe $2 $3 $4 $5 ${6:-400}"; wait=1.5 ;;
  key) number "$2"; action="keyevent $2"; wait=${3:-1} ;;
  *) echo '用法 wt.sh top | shot 路径 | tap X Y [等待秒] | swipe X Y X Y [毫秒] | key 键码 [等待秒]' >&2; exit 2 ;;
esac
[[ $wait =~ ^[0-9]+([.][0-9]+)?$ ]] || exit 2
wd sh "$guard; input $action && sleep $wait"

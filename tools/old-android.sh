#!/usr/bin/env bash
# 无界面的旧版安卓模拟器，检查应用在没有 RuntimeShader 的系统（安卓 8 到 12）上能不能用。
# 用法 bash tools/old-android.sh start [API 级别，默认 29，即安卓 10] | stop | crashes
# 首次使用先下载镜像（约 3 GB）：sdkmanager 'system-images;android-29;default;x86_64'
# 有 /dev/kvm 权限时约半分钟启动；没有时用软件模拟，启动约两分钟，应用首次打开约一分半。占约 3 GB 内存，不要与构建同时运行。
# 安卓 10 上 screencap 偶尔得到全黑的图，同时 log.txt 多一行 “openColorBuffer … not found”：模拟器太慢，丢了截图自己的缓冲，
# 屏幕上的画面是好的。再截一次，或用 `adb emu screenrecord screenshot 目录` 从主机侧截图。
set -euo pipefail
sdk=${ANDROID_HOME:-$HOME/Android/sdk}
export ANDROID_AVD_HOME=$HOME/.cache/ink-music-avd
[[ -d $HOME/Android/jdk17 ]] && export JAVA_HOME=$HOME/Android/jdk17
serial=emulator-5580
api=${2:-29}
adb() { "$sdk/platform-tools/adb" -s "$serial" "$@"; }
case ${1:-} in
  start)
    mkdir -p "$ANDROID_AVD_HOME"
    [[ -f $ANDROID_AVD_HOME/ink$api.ini ]] || echo no | "$sdk/cmdline-tools/latest/bin/avdmanager" create avd -n ink$api -k 'system-images;android-'"$api"';default;x86_64' -d pixel_3 >/dev/null
    accel=on
    if [[ ! -w /dev/kvm ]]; then accel=off; export ANDROID_I_WANT_MY_TCG=yes; fi
    nohup "$sdk/emulator/emulator" -avd ink$api -port 5580 -no-window -no-audio -no-boot-anim -no-snapshot -accel $accel \
      -memory 2560 -cores 6 -gpu swiftshader_indirect -skin 540x1080 > "$ANDROID_AVD_HOME/log.txt" 2>&1 &
    for _ in {1..100}; do
      sleep 3
      [[ $(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r') == 1 ]] || continue
      # 软件模拟很慢：屏幕要小（窗口等画面超过 4 秒，安卓 10 就不再刷新它，回桌面再打开才恢复），不弹「无响应」
      adb shell 'settings put global hide_error_dialogs 1; wm density 220'
      echo "$serial 已启动，安卓 $(adb shell getprop ro.build.version.release)"; exit 0
    done
    echo "没有启动，见 $ANDROID_AVD_HOME/log.txt" >&2; exit 1 ;;
  stop) adb emu kill ;;
  crashes) adb logcat -d -b crash ;;
  *) sed -n '2,5p' "$0"; exit 1 ;;
esac

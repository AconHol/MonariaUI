#!/usr/bin/env bash
# 在当前检出目录验证并发布两个变体。签名材料由构建机提供。
set -euo pipefail
fail() { echo "发布中止，$*" >&2; exit 1; }
[[ $# == 1 && $1 =~ ^[0-9]+(\.[0-9]+)+([-+][A-Za-z0-9.-]+)?$ ]] || fail '用法 bash tools/release.sh <versionName>'
version=$1
out=/mnt/Storage1/outputs/ink-music-local
mounted() {
  mountpoint -q /mnt/Storage1 && [[ -d $out && -w $out ]] && findmnt -rn -T "$out" -o FSTYPE | grep -qx cifs ||
    fail '/mnt/Storage1 未挂载为 CIFS 或输出目录不可写，请检查 Windows 主机和共享盘。'
}
mounted
cd "$(dirname "$0")/.."
bash tools/local/guard.sh || fail '含有账号或平台接口代码。'
app=android/app/build.gradle.kts
name=$(sed -nE 's/^[[:space:]]*versionName *= *"([^"]+)".*/\1/p' "$app")
code=$(sed -nE 's/^[[:space:]]*versionCode *= *([0-9]+).*/\1/p' "$app")
[[ $name == "$version" && $code =~ ^[0-9]+$ ]] || fail "$app 的版本为 $name ($code)，请核对参数 $version。"
export JAVA_HOME="$HOME/Android/jdk17"
export PATH="$JAVA_HOME/bin:$PATH"
bt=$(find "$HOME/Android/sdk/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)
[[ -x $bt/aapt2 && -x $bt/apksigner ]] || fail '缺少 aapt2 或 apksigner。'
cache="$HOME/.cache/ink-music-build/$(basename "$PWD")"
cert=28f7d06b43592fbd29970506a71eca3670a10932916efbbc9d176dd47854a84c
verify() {
  local file=$1 package=$2 info digest
  info=$("$bt/aapt2" dump badging "$file" | sed -n '1p') || fail "无法读取 $file"
  [[ $info == "package: name='$package' versionCode='$code' versionName='$version'"* ]] || fail "包名或版本不符 $file"
  digest=$("$bt/apksigner" verify --print-certs "$file" | awk '/certificate SHA-256 digest:/ {print $NF}' | sort -u) || fail "签名无效 $file"
  [[ $digest == "$cert" ]] || fail "签名证书不匹配 $file"
  echo "$package $version ($code) SHA-256 $digest"
}
stage=()
cleanup() {
  rm -f -- "${stage[@]}"
  bash android/gw --stop
}
trap cleanup EXIT
bash android/gw test :app:assembleLiveDebug :app:assembleFakeDebug || fail '测试或调试构建失败。'
python3 - "$cache" <<'PY'
import sys, pathlib, xml.etree.ElementTree as ET
suites = [ET.parse(f).getroot() for f in pathlib.Path(sys.argv[1]).glob('**/test-results/*/TEST-*.xml')]
n, failed, errors, skipped = (sum(int(s.get(k,0)) for s in suites) for k in ('tests','failures','errors','skipped'))
print(f'测试 {n}，失败 {failed}，错误 {errors}，跳过 {skipped}')
if not n or failed or errors: sys.exit('发布中止，请核对测试报告。')
PY
bash android/gw :app:assembleLiveRelease :app:assembleFakeRelease || fail '正式构建失败。'
mounted
mkdir -p "$out/apk/$version" || fail '无法创建版本目录。'
dest=()
sources=()
compare() {
  local attempt
  for attempt in 1 2 3; do
    cmp -s "$1" "$2" && return 0
    sleep 2
  done
  fail "内容不一致 $2"
}
for flavor in live fake; do
  src="$cache/app/outputs/apk/$flavor/release/app-$flavor-release.apk"
  pkg=ink.music.local
  if [[ $flavor == fake ]]; then pkg=ink.music.local.fake; fi
  verify "$src" "$pkg"
  for path in "$out/apk/$version/Monaria-Local-$version-$flavor-release.apk" "$out/monaria-local-$flavor-release.apk"; do
    mounted
    tmp=$(mktemp "$path.XXXXXX") || fail "无法写入 $path"
    stage+=("$tmp")
    dest+=("$path")
    sources+=("$src")
    cp -- "$src" "$tmp" || fail "复制失败 $path"
    compare "$src" "$tmp"
    verify "$tmp" "$pkg"
  done
done
for i in "${!stage[@]}"; do
  mounted
  mv -fT -- "${stage[i]}" "${dest[i]}" || fail "更新失败 ${dest[i]}"
  compare "${sources[i]}" "${dest[i]}"
  sha256sum "${dest[i]}"
done
echo "发布完成 $version"

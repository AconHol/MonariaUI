#!/usr/bin/env bash
# Fails if anything of the platforms or of signing in is in the sources: this branch has neither.
# (Platform names stay: an LX script or a MusicFree plugin says which one a song's id belongs to. So do the hosts of
# cover pictures, which only take a size.)
set -euo pipefail
cd "$(dirname "$0")/../.."
bad='MUSIC_U|LoginMethod|LoginRequired|WebSignIn|SignInService|createQr|loginBy|switchTo\(|NeteaseApi|NeteaseClient|EapiCrypto|QqApi|QqTransport|KgApi|KgTransport|PlaybackScrobbles|ListeningLog|ListenTogether|FloatingRecognize|AudioMatchApi|/eapi/|/weapi/|music\.163\.com|y\.qq\.com|qq\.com/|kugou\.com'
found=0
if grep -rnE --include='*.kt' --include='*.kts' --include='*.xml' --include='*.js' --include='*.html' --exclude-dir=build "$bad" android | grep -v '?param='; then
  echo '以上内容属于账号或平台接口，这个分支不应包含。' >&2; found=1
fi
for gone in android/data/netease android/ui/screens/src/main/assets/afp docs/api-contract.md docs/backend-plan.md docs/backend-status.md docs/contract-requests.md docs/bug-review.md docs/features.md tools/codex tools/land.sh; do
  if [[ -n $(git ls-files -- "$gone") ]]; then echo "$gone 不属于这个分支。" >&2; found=1; fi
done
if grep -rnE '^(<<<<<<<|>>>>>>>)' --include='*.kt' --include='*.kts' --include='*.xml' --include='*.md' --include='*.toml' android docs AGENTS.md README.md; then
  echo '还有未解决的冲突。' >&2; found=1
fi
(( found == 0 )) && echo '检查通过：没有账号或平台接口代码。'
exit "$found"

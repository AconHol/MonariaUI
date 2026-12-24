#!/usr/bin/env bash
# 把 main 的改动合入 local 分支。
#   bash tools/local/sync-main.sh            合并 main，处理能自动处理的部分，列出剩下的冲突
#   bash tools/local/sync-main.sh --check    解决冲突后重新裁剪文案并检查
# 不会提交。检查通过并跑完测试后再用 git commit 完成合并。
set -euo pipefail
cd "$(dirname "$0")/../.."
fail() { echo "同步中止，$*" >&2; exit 1; }
ui=android/ui/screens/src/main/kotlin/ink/music/ui
[[ $(git branch --show-current) == local ]] || fail '当前不在 local 分支。'

finish() {
  # 两份文案不在这个分支上修改，总是取 main 的内容再裁剪（本分支自己的文案在 L10nLocal.kt）
  # 在本机磁盘上生成再直接写入暂存区：网络共享盘上刚写完的文件偶尔会读回全零
  local left blob
  made=$(mktemp -d); trap 'rm -rf -- "$made"' EXIT
  for name in L10n.kt Changelog.kt; do git show "$1:$ui/$name" > "$made/$name"; done
  python3 tools/local/prune.py "$made"
  for name in L10n.kt Changelog.kt; do
    blob=$(git hash-object -w "$made/$name")
    git update-index --cacheinfo "100644,$blob,$ui/$name"
    git checkout-index -fu -- "$ui/$name"
  done
  left=$(git diff --name-only --diff-filter=U)
  if [[ -n $left ]]; then
    printf '\n需要手动处理的冲突：\n%s\n\n处理并 git add 之后运行 bash tools/local/sync-main.sh --check\n' "$left"
    exit 1
  fi
  bash tools/local/guard.sh
  left=$(git diff --cached --numstat HEAD -- '*.kt' '*.kts' '*.xml' '*.md' '*.sh' '*.py' '*.toml' | sed -n 's/^-\t-\t//p')
  [[ -z $left ]] || fail "暂存区里这些文件的内容损坏（含空字节），请重新 git add：$left"
  git diff --check HEAD
  printf '\n接下来：\n  bash android/gw test :app:assembleLiveDebug :app:assembleFakeDebug\n  git commit        （完成合并）\n'
}

merging=$(git rev-parse -q --verify MERGE_HEAD || true)
if [[ ${1:-} == --check ]]; then finish "${merging:-$(git merge-base HEAD main)}"; exit; fi
from=${1:-main}
[[ -z $merging ]] || fail '有未完成的合并。解决冲突后用 --check，或用 git merge --abort 放弃。'
[[ -z $(git status --porcelain) ]] || fail '工作树有未提交的改动。'
if git merge-base --is-ancestor "$from" HEAD; then echo "已包含 $from 的全部改动。"; exit; fi
git log --oneline --no-decorate "HEAD..$from"
# （不推断目录改名：平台目录里的新文件留在原处，由下面删除，而不是被搬进别的模块）
git -c merge.directoryRenames=false merge --no-commit --no-ff "$from" || true
git rev-parse -q --verify MERGE_HEAD >/dev/null || fail '合并没有开始，请查看上面的信息。'

# main 改了而这里已删除的文件：保持删除
git status --porcelain -z | tr '\0' '\n' | sed -n 's/^DU //p' | while IFS= read -r path; do
  git rm -q --cached -- "$path"; rm -f -- "$path"; echo "保持删除 $path"
done
# 这个分支自己的文档：保留这里的版本
for own in README.md AGENTS.md NOTICE docs/RELEASING.md; do
  git diff --quiet "$(git merge-base HEAD "$from")" "$from" -- "$own" || echo "main 改过 $own，已保留本分支的版本，请看看有没有要跟上的。"
  git checkout -q HEAD -- "$own"
done
# main 在这个分支没有的目录里新增的文件
for gone in android/data/netease tools/codex; do
  git ls-files -- "$gone" | while IFS= read -r path; do git rm -qf -- "$path"; echo "不引入 $path"; done
done
finish "$from"

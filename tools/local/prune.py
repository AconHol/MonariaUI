#!/usr/bin/env python3
"""Takes main's L10n.kt and Changelog.kt down to what this branch has.

Both files grow with every change on main, and most of what they say about accounts and platforms has no place here.
So they are never edited on this branch: sync-main.sh takes them from main and runs this over them, in the folder given
(on the local disk: the network share has given back a file just written as zeros).
  L10n.kt       entries whose Chinese text is used nowhere in the sources go; this branch's own are in L10nLocal.kt,
                which tx() asks first
  Changelog.kt  lines about accounts, platforms and what only they offer go, and releases left without a line
Running it again changes nothing.
"""
import re
import sys
from pathlib import Path

ANDROID = Path(__file__).resolve().parents[2] / "android"
TEXT = r'"(?:[^"\\]|\\.)*"'
ENTRY = re.compile(rf'({TEXT})\s+to\s+{TEXT}(?:\s*\+\s*{TEXT})*\s*,?[ \t]*')
# what a line of the changelog must not be about
GONE = re.compile("登录|账号|网易云|QQ|酷狗|微信|扫码|一起听|识曲|上报|心动模式|每日推荐|私人 ?FM|云盘|听歌排行|会员|VIP|雷达|评论|"
                  "关注|粉丝|音乐回忆|相似歌曲|热搜|新歌速递|根据歌曲推荐|切换音源|收藏的?歌单|官方客户端|刷歌|大家都在听")


def used() -> set:
    found = set()
    for path in ANDROID.glob("**/src/*/kotlin/**/*.kt"):
        if "/build/" in str(path) or "/src/test/" in str(path):
            continue
        text = path.read_text(encoding="utf-8")
        # these name every text there is; what they show themselves goes through tx() like the rest
        listing = path.name in ("L10n.kt", "L10nLocal.kt", "Changelog.kt")
        found.update(re.findall(rf"\btxf?\(({TEXT})", text) if listing else re.findall(TEXT, text))
    return found


def l10n(source: str, keep: set) -> str:
    if "EN_LOCAL[zh]" not in source:
        lookup = "if (Lang.en) EN[zh]"
        if source.count(lookup) != 1:
            sys.exit("L10n.kt: tx() is not what it was")
        source = source.replace(lookup, "if (Lang.en) EN_LOCAL[zh] ?: EN[zh]")
    head, mark, body = source.partition("val EN: Map<String, String> = mapOf(\n")
    if not mark:
        sys.exit("L10n.kt: the map is not where it was")
    body, end, rest = body.rpartition("\n)")
    body = ENTRY.sub(lambda m: m[0] if m[1] in keep else "", body)
    lines = [line.rstrip() for line in body.split("\n")]
    return head + mark + "\n".join(line for line in lines if line) + end + rest


def changelog(source: str) -> str:
    def release(m):
        zh, en = (re.findall(rf"^ +{TEXT},?$", part, re.M) for part in (m[2], m[3]))
        if len(zh) != len(en):
            sys.exit(f"Changelog.kt: {m[1]!r} has {len(zh)} Chinese and {len(en)} English lines")
        kept = [(a, b) for a, b in zip(zh, en) if not GONE.search(a)]
        if not kept:
            return ""
        return (m[1] + "\n" + "\n".join(a for a, _ in kept) + "\n    ), listOf(\n" + "\n".join(b for _, b in kept) + "\n    )),\n")
    return re.sub(r'^(    Release\("[^"]+", "[^"]+", listOf\()\n(.*?)\n    \), listOf\(\n(.*?)\n    \)\),?\n', release, source, flags=re.M | re.S)


if __name__ == "__main__":
    for name, change in (("L10n.kt", lambda s: l10n(s, used())), ("Changelog.kt", changelog)):
        path = Path(sys.argv[1]) / name
        before = path.read_text(encoding="utf-8")
        after = change(before)
        if after != before:
            path.write_text(after, encoding="utf-8")
        print(f"{name}: {len(before.splitlines())} -> {len(after.splitlines())} lines")

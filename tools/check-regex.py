#!/usr/bin/env python3
"""Finds regular expressions that Android refuses although the JVM of the unit tests takes them.

Android's engine (ICU) wants every literal brace outside [...] escaped: Regex("a}") passes all unit tests and throws
PatternSyntaxException on a phone.
"""
import re
import sys
from pathlib import Path

LITERAL = r'"""(.*?)"""(?!")|"((?:[^"\\\n]|\\.)*)"'
CALL = re.compile(rf'(?:\bRegex|\bPattern\.compile|\bsegment)\(\s*(?:{LITERAL})|(?:{LITERAL})\.toRegex\(', re.S)
# what a brace may belong to: an escape, a property or code point, a set, a count, a Kotlin template
FINE = re.compile(r'\$\{[^}]*\}|\\[pPxN]\{[^}]*\}|\\.|\[\^?\]?(?:\\.|\[[^\]]*\]|[^\]\\])*\]|\{\d+(?:,\d*)?\}', re.S)

bad = seen = 0
for path in sorted((Path(__file__).resolve().parents[1] / "android").glob("**/src/*/kotlin/**/*.kt")):
    text = path.read_text(encoding="utf-8")
    for m in CALL.finditer(text):
        raw, plain = m[1] or m[3], m[2] or m[4]
        pattern = raw if raw is not None else (plain or "").replace("\\\\", "\\")
        seen += 1
        if re.search(r"[{}]", FINE.sub("", pattern)):
            bad += 1
            print(f"{path}:{text.count(chr(10), 0, m.start()) + 1}: {pattern}")
if bad or not seen:
    sys.exit(f"{bad} 个正则在 Android 上会出错：[...] 以外的花括号要写成 \\{{ 和 \\}}。")
print(f"正则检查通过（{seen} 个）。")

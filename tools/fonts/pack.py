#!/usr/bin/env python3
"""Packs the bundled fonts for the APK: python3 tools/fonts/pack.py <folder with the original .ttf/.otf files>

Writes android/ui/theme/src/main/assets/fonts/: every font as xz (cut into parts that unpack side by side) and
index.txt, one line per font: <file> <bytes> <first 16 hex digits of its SHA-256> <bytes per part>.
The app unpacks them once (BundledFonts.kt). The bytes that come out are the originals, so nothing drawn changes.
`pack.py --unpack <folder>` writes the originals back from the assets.
"""
import hashlib, lzma, pathlib, sys
from concurrent.futures import ThreadPoolExecutor

OUT = pathlib.Path(__file__).resolve().parents[2] / "android/ui/theme/src/main/assets/fonts"
PART = 6_400_000
# A 4 MiB dictionary is all the heap a phone needs per part; the size is within 3 % of the best setting.
FILTERS = [{"id": lzma.FILTER_LZMA2, "preset": 9 | lzma.PRESET_EXTREME, "dict_size": 4 << 20, "lc": 4, "lp": 0, "pb": 0}]


def squeeze(data):
    packed = lzma.compress(data, format=lzma.FORMAT_XZ, check=lzma.CHECK_CRC32, filters=FILTERS)
    assert lzma.decompress(packed) == data
    return packed


def pack(source):
    fonts = sorted(p for p in source.iterdir() if p.suffix in (".ttf", ".otf"))
    if not fonts: sys.exit(f"no fonts in {source}")
    jobs, index = [], []
    for font in fonts:
        data = font.read_bytes()
        index.append(f"{font.name} {len(data)} {hashlib.sha256(data).hexdigest()[:16]} {PART}")
        jobs += [(f"{font.name}.{at // PART}.xz", data[at:at + PART]) for at in range(0, len(data), PART)]
    with ThreadPoolExecutor(4) as pool: packed = list(pool.map(squeeze, [data for _, data in jobs]))
    OUT.mkdir(parents=True, exist_ok=True)
    for old in OUT.iterdir(): old.unlink()
    for (name, _), data in zip(jobs, packed): (OUT / name).write_bytes(data)
    (OUT / "index.txt").write_text("\n".join(index) + "\n")
    print(f"{len(fonts)} fonts, {sum(int(l.split()[1]) for l in index)} -> {sum(map(len, packed))} bytes in {len(jobs)} parts")


def unpack(target):
    target.mkdir(parents=True, exist_ok=True)
    for line in (OUT / "index.txt").read_text().splitlines():
        name, size, digest, part = line.split()
        data = b"".join(lzma.decompress((OUT / f"{name}.{i}.xz").read_bytes()) for i in range(-(-int(size) // int(part))))
        if len(data) != int(size) or not hashlib.sha256(data).hexdigest().startswith(digest): sys.exit(f"{name} is damaged")
        (target / name).write_bytes(data)
        print(name, "ok")


if len(sys.argv) == 3 and sys.argv[1] == "--unpack": unpack(pathlib.Path(sys.argv[2]))
elif len(sys.argv) == 2: pack(pathlib.Path(sys.argv[1]))
else: sys.exit(__doc__)

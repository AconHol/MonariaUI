"""Read what measure.sh fx pulled: GPU time per drawing mode and pixel diffs.

    python3 fxcmp.py <dir> [<baseline dir>]

<dir> holds xs_<step>_<bits>.png and xsf_<step>_<bits>.txt from device/fx_search.sh (steps 1..5 = bits 0 1 2 4 0).
Step 5 repeats step 1 as a control: if they differ, something on screen is moving. With a baseline dir (the same
run on the build before your change), step 1 is compared with the baseline's step 1: an optimisation must give
[0, 0, 0, 0] apart from live content such as the mini player's progress line (rows ~1518-1520 at 900x1800).
Diff buckets: pixels whose largest channel difference is <=2, <=8, <=30, >30; then the box they fall in.
"""
import glob, os, sys
from PIL import Image
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from frames import gpu_p50

NAMES = {'0': 'normal', '1': 'blur only', '2': 'shader only', '4': 'no effect'}


def diff(a, b):
    A = Image.open(a).convert('RGB'); B = Image.open(b).convert('RGB'); pa = A.load(); pb = B.load(); W, H = A.size
    h = [0, 0, 0, 0]; box = None
    for y in range(60, min(H, 1560)):          # below the status bar, above the tab bar
        for x in range(W):
            if pa[x, y] != pb[x, y]:
                m = max(abs(pa[x, y][i] - pb[x, y][i]) for i in range(3))
                h[0 if m <= 2 else 1 if m <= 8 else 2 if m <= 30 else 3] += 1
                box = (x, y, x, y) if box is None else (min(box[0], x), min(box[1], y), max(box[2], x), max(box[3], y))
    return h, box


if len(sys.argv) < 2: print(__doc__); sys.exit(2)
d = sys.argv[1]
fs = sorted(glob.glob(f'{d}/xsf_*.txt'), key=lambda f: int(os.path.basename(f).split('_')[1]))
for f in fs:
    _, i, b = os.path.basename(f)[:-4].split('_'); n, m = gpu_p50(f)
    print(f"{i} {NAMES.get(b, b):12s} frames {n:3d}  gpu p50 {m:7.1f} ms")
png = lambda dd, i, b: f'{dd}/xs_{i}_{b}.png'
print('control, step 1 vs 5:', diff(png(d, 1, 0), png(d, 5, 0)))
if len(sys.argv) > 2:
    print('step 1 vs baseline  :', diff(png(d, 1, 0), png(sys.argv[2], 1, 0)))

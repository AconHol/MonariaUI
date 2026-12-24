"""Drive Waydroid from Python: sh(), pull(), tap by visible text (uiautomator), screenshots.

Files land in OUT: $PERF_OUT, default <tmp>/ink-perf. Keep it on local disk, not the network share.
"""
import os, re, subprocess, tempfile, time

T = os.path.dirname(os.path.abspath(__file__))
OUT = os.environ.get('PERF_OUT') or os.path.join(tempfile.gettempdir(), 'ink-perf')
os.makedirs(os.path.join(OUT, 'shots'), exist_ok=True)


def sh(cmd, timeout=120):
    return subprocess.run(['bash', f'{T}/wd.sh', 'sh', cmd], capture_output=True, text=True, timeout=timeout).stdout


def pull(remote, local):
    subprocess.run(['bash', f'{T}/wd.sh', 'pull', remote, local], timeout=120)


def nodes():
    sh('uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; chmod 644 /data/local/tmp/ui.xml')
    pull('ui.xml', f'{OUT}/ui.xml')
    sh('rm -f /data/local/tmp/ui.xml')
    x = open(f'{OUT}/ui.xml', encoding='utf8', errors='replace').read()
    out = []
    for m in re.finditer(r'<node [^>]*>', x):
        n = m.group(0)
        t = re.search(r' text="([^"]*)"', n); d = re.search(r'content-desc="([^"]*)"', n)
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
        if b: out.append(((t.group(1) if t else '') or (d.group(1) if d else ''), tuple(map(int, b.groups()))))
    return out


def find(text, exact=False, nth=0):
    hits = [(t, b) for t, b in nodes() if (t == text if exact else text in t)]
    return hits[nth] if len(hits) > nth else None


def tap(text, exact=False, nth=0, wait=2.5):
    h = find(text, exact, nth)
    if not h: print('  not found:', text); return False
    x0, y0, x1, y1 = h[1]; sh(f'input tap {(x0 + x1) // 2} {(y0 + y1) // 2}'); time.sleep(wait); return True


def shot(name):
    sh(f'screencap -p /data/local/tmp/{name}.png; chmod 644 /data/local/tmp/{name}.png')
    pull(f'{name}.png', f'{OUT}/shots/{name}.png')
    sh(f'rm -f /data/local/tmp/{name}.png')

"""Main-thread time in an ART method trace (`am profile start --sampling 500 <pkg> <file>`), de-obfuscated with R8's mapping.

    python3 mtrace.py <trace> <mapping.txt>                        top inclusive and self wall time
    python3 mtrace.py <trace> <mapping.txt> --under NAME [depth]   what runs under the nearest frame matching NAME

mapping.txt for a release build: ~/.cache/ink-music-build/ink-music/app/outputs/mapping/<flavor>Release/mapping.txt
(it must come from the same build as the installed APK). Times are wall clock in ms; nested recursion counts twice.
"""
import collections, re, struct, sys


def load(trace, mapping):
    d = open(trace, 'rb').read(); i = d.index(b'SLOW'); head = d[:i].decode('utf8', 'replace')
    cls = {}; meth = collections.defaultdict(dict); cur = None
    for line in open(mapping, encoding='utf8', errors='replace'):
        if not line.startswith(' ') and '->' in line:
            a, b = line.rstrip(':\n').split(' -> ', 1); cls[b.strip()] = a.strip(); cur = b.strip()
        elif cur and '->' in line:
            m = re.match(r'\s+(?:\d+:\d+:)?(\S+) (\S+)\(.*\)(?::\d+(?::\d+)?)? -> (\S+)', line)
            if m: meth[cur].setdefault(m.group(3), m.group(2))
    names = {}; sec = None
    for line in head.split('\n'):
        if line.startswith('*'): sec = line; continue
        if sec == '*methods' and line:
            p = line.split('\t')
            if len(p) > 2:
                c = p[1]; names[int(p[0], 16)] = cls.get(c, c).split('.')[-1] + '.' + meth.get(c, {}).get(p[2], p[2])
    _, _ver, off, _start = struct.unpack_from('<IHHQ', d, i); rs = struct.unpack_from('<H', d, i + 16)[0]
    return d, i + off, rs, names


def walk(trace, mapping, on_exit):
    """Calls on_exit(name, inclusive_us, child_us, stack_names) for every main-thread method exit."""
    d, pos, rs, names = load(trace, mapping); st = []
    while pos + rs <= len(d):
        tid, mv, _cpu, wall = struct.unpack_from('<HIII', d, pos); pos += rs
        if tid != 1: continue
        m = mv & ~3
        if mv & 3 == 0: st.append([m, wall, 0])
        else:
            while st:
                mm, w0, ch = st.pop(); dt = wall - w0
                if st: st[-1][2] += dt
                on_exit(names.get(mm, hex(mm)), dt, ch, st, names)
                if mm == m: break


if __name__ == '__main__':
    if len(sys.argv) < 3: print(__doc__); sys.exit(2)
    trace, mapping = sys.argv[1], sys.argv[2]
    if len(sys.argv) > 4 and sys.argv[3] == '--under':
        target = sys.argv[4]; depth = int(sys.argv[5]) if len(sys.argv) > 5 else 1; got = collections.Counter()

        def under(n, dt, ch, st, names):
            stack = [names.get(f[0], hex(f[0])) for f in st]
            for k in range(len(stack) - 1, -1, -1):
                if target in stack[k]:
                    if len(stack) - k == depth: got[n] += dt
                    break
        walk(trace, mapping, under)
        for k, v in got.most_common(30): print(f"{v / 1000:8.1f} {k[:140]}")
    else:
        incl = collections.Counter(); selfc = collections.Counter()

        def top(n, dt, ch, st, names): incl[n] += dt; selfc[n] += dt - ch
        walk(trace, mapping, top)
        print('-- inclusive'); [print(f"{v / 1000:8.1f} {k[:140]}") for k, v in incl.most_common(45)]
        print('-- self'); [print(f"{v / 1000:8.1f} {k[:140]}") for k, v in selfc.most_common(15)]

"""Summarise `dumpsys gfxinfo <pkg> framestats` dumps (MainActivity window, normal frames only).

    python3 frames.py <dump>...           frames and GPU p50/min/max per dump
    python3 frames.py --heavy <dump>...   also the heavy frames: (ms since the first frame, GPU ms, late ms)

GPU  = FrameCompleted - SwapBuffers: RenderThread/GPU work after the frame was handed over.
late = HandleInputStart - IntendedVsync: how long after vsync the main thread got to the frame. On Waydroid this is
       the touch stall: the main thread sits in HardwareRenderer.nSyncAndDrawFrame until the previous frame's GPU work
       ends, so a heavy GPU frame shows up as a late next frame.
"""
import sys


def main_rows(fn):
    win = None; h = None; rows = []; inprof = False
    for l in open(fn).read().split('\n'):
        if l.startswith('Window:'): win = l
        if l.startswith('---PROFILEDATA---'): inprof = not inprof; h = None; continue
        if inprof and l.startswith('Flags,'): h = l.split(','); continue
        if inprof and h and l and l[0].isdigit() and win and 'MainActivity' in win:
            v = l.split(','); r = dict(zip(h, map(int, [x or 0 for x in v[:len(h)]])))
            if r['Flags'] == 0: rows.append(r)
    return rows


def gpu_ms(r): return (r['FrameCompleted'] - r['SwapBuffers']) / 1e6
def late_ms(r): return (r['HandleInputStart'] - r['IntendedVsync']) / 1e6


def gpu_p50(fn):
    g = sorted(gpu_ms(r) for r in main_rows(fn) if r['FrameCompleted'] > r['SwapBuffers'])
    return len(g), (g[len(g) // 2] if g else 0.0)


if __name__ == '__main__':
    heavy = '--heavy' in sys.argv
    for fn in [a for a in sys.argv[1:] if a != '--heavy']:
        rows = main_rows(fn)
        if not rows: print(fn, 'no MainActivity frames'); continue
        g = sorted(gpu_ms(r) for r in rows)
        late = [late_ms(r) for r in rows]
        big = [x for x in g if x > 100]
        print(f"{fn}: frames {len(rows)}  gpu p50 {g[len(g) // 2]:.1f}  max {g[-1]:.1f} ms  |  "
              f"gpu>100ms {len(big)} (sum {sum(big):.0f} ms)  max late {max(late):.0f} ms  late>100ms {sum(1 for x in late if x > 100)}")
        if heavy:
            t0 = rows[0]['IntendedVsync']
            print('   ', [(round((r['IntendedVsync'] - t0) / 1e6), round(gpu_ms(r)), round(late_ms(r)))
                          for r in rows if gpu_ms(r) > 100 or late_ms(r) > 100])

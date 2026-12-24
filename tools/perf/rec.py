"""Screen recording on Waydroid: p = start(name, secs); ...interact...; frames = finish(p, name).

finish() pulls OUT/<name>.mp4, splits it into OUT/fr_<name>/NNN.png (one PNG per recorded frame) and deletes the
device copy. Delete the mp4 and the frames as soon as you have looked at them.
"""
import glob, os, subprocess, time
from ui import sh, pull, T, OUT


def start(name, secs):
    return subprocess.Popen(['bash', f'{T}/wd.sh', 'sh', f'screenrecord --time-limit {secs} /data/local/tmp/{name}.mp4'],
                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def finish(p, name, crop=None, every=1):
    p.wait(); time.sleep(1)
    sh(f'chmod 644 /data/local/tmp/{name}.mp4')
    pull(f'{name}.mp4', f'{OUT}/{name}.mp4')
    d = f'{OUT}/fr_{name}'; os.makedirs(d, exist_ok=True)
    for f in glob.glob(d + '/*.png'): os.remove(f)
    vf = []
    if crop: vf.append(f'crop={crop}')
    if every > 1: vf.append(f"select=not(mod(n\\,{every}))")
    cmd = ['ffmpeg', '-loglevel', 'fatal', '-i', f'{OUT}/{name}.mp4', '-fps_mode', 'passthrough']
    if vf: cmd += ['-vf', ','.join(vf)]
    subprocess.run(cmd + [f'{d}/%03d.png'])
    sh(f'rm -f /data/local/tmp/{name}.mp4')
    return sorted(glob.glob(d + '/*.png'))

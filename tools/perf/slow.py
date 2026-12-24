"""Slow-motion recordings of real scenarios on the LIVE build (ink.music, real API, anonymous).

    python3 slow.py home|tap|search|comments

Animations run 20x slower (animator_duration_scale 20) while recording 22 s, so a 0.5 s ink effect spans ~10 s of
video. Output: OUT/s_<name>.mp4 and OUT/fr_<name>/*.png (see rec.py). Tap coordinates assume `wm size 900x1800`.
  home      search tab -> 发现: covers and lists of the home page arriving
  tap       a playlist (3778678), first row playing, then tapping another row
  search    cold start -> 搜索 tab: the hot list (热搜榜) appearing
  comments  playlist -> play the first row -> open the player -> comments button: comments loading
"""
import sys, time
from ui import sh
from rec import start, finish

OPEN = 'am force-stop ink.music; am start -W -n ink.music/ink.music.MainActivity'
PLAYLIST = ' --el ink.music.open.playlist 3778678 --es ink.music.open.title hot'
which = sys.argv[1] if len(sys.argv) > 1 else ''
sh('settings put global animator_duration_scale 1')
try:
    if which == 'home':
        sh(OPEN + ' >/dev/null'); time.sleep(12)
        sh('input tap 450 1701'); time.sleep(4)
        sh('settings put global animator_duration_scale 20'); time.sleep(1)
        p = start('s_home', 22); time.sleep(1.5)
        sh('input tap 174 1701')
        fr = finish(p, 's_home')
    elif which == 'tap':
        sh(OPEN + PLAYLIST + ' >/dev/null'); time.sleep(12)
        sh('input tap 300 1260'); time.sleep(6)
        sh('settings put global animator_duration_scale 20'); time.sleep(1)
        p = start('s_tap', 22); time.sleep(1.5)
        sh('input tap 300 1468')
        fr = finish(p, 's_tap')
    elif which == 'search':
        sh(OPEN + ' >/dev/null'); time.sleep(12)
        sh('settings put global animator_duration_scale 20'); time.sleep(1)
        p = start('s_search', 22); time.sleep(1.5)
        sh('input tap 450 1701')
        fr = finish(p, 's_search')
    elif which == 'comments':
        sh(OPEN + PLAYLIST + ' >/dev/null'); time.sleep(12)
        sh('input tap 300 1260'); time.sleep(5)
        sh('input tap 300 1572'); time.sleep(4)
        sh('settings put global animator_duration_scale 20'); time.sleep(1)
        p = start('s_comments', 22); time.sleep(1.5)
        sh('input tap 354 1650')
        fr = finish(p, 's_comments')
    else:
        print(__doc__); sys.exit(2)
finally:
    sh('settings put global animator_duration_scale 1')
print(len(fr), 'frames')

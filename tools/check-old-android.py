"""检查安装包里有没有一加载就会在旧系统上出错的类。用法 python3 tools/check-old-android.py <apk> <mapping.txt>

文件级的变量和 object 在类第一次用到时就初始化，外面的版本判断管不到。初始化里用到比 minSdk 新的安卓类或方法
（连「某个新类的数组」也算），旧系统会直接崩溃：0.24.3 到 0.28.7 在安卓 10 上打不开就是这个原因。lint 不查这一项。
应用自己的方法里建新类的数组也查：listOf(a, b) 会先建一个 a 的类型的数组，里面全是 null 也一样崩溃（安卓 8、9 的字体）。
这种要在同一个方法里、建数组之前先判断版本。
另外检查源码里的 remember { if (runtimeShaders) … } 和 by lazy { if (runtimeShaders) … }：取出的值要转换成新系统的类型，
值是 null 也会去找这个类，旧系统同样崩溃；里面换成别的条件（if (host != null) …）也一样。判断要写在外面：if (runtimeShaders) remember { … } else null。
源码里也不直接用 BlendMode.Multiply 等安卓 10 才有的混合模式：Compose 在安卓 8、9 上会改成直接覆盖，要用 multiplyBlend。
改法：初始化的用 by lazy，或放进只在新系统上才用到的 object（类名以 Api 或 Impl 加数字结尾，例如 Api33，本检查会跳过）。
第三方库的初始化里自己判断了系统版本的也跳过。"""
import collections, os, pathlib, re, subprocess, sys, tempfile, zipfile
import xml.etree.ElementTree as ET

MIN = 26
apk, mapping = sys.argv[1:3]
sdk = os.environ.get('ANDROID_HOME') or os.path.expanduser('~/Android/sdk')
newest = lambda d: os.path.join(sdk, d, max(os.listdir(os.path.join(sdk, d)), key=lambda n: [int(x) for x in re.findall(r'\d+', n)]))
since = {}
for c in ET.parse(newest('platforms') + '/data/api-versions.xml').getroot().iter('class'):
    name, own = c.get('name'), int(float(c.get('since', '1')))
    since[name] = own
    for m in c:
        if m.get('since') and m.get('name'): since[name + '.' + m.get('name')] = max(own, int(float(m.get('since'))))
original = {}
for line in open(mapping, encoding='utf8'):
    if line[0] not in ' #' and ' -> ' in line:
        a, b = line.rstrip(':\n').split(' -> '); original[b] = a
name = lambda c: original.get(c, c)

ref = re.compile(r'\[*L([\w/$-]+);(?:\.([\w<>$-]+):([^\s,}]+))?')
uses = collections.defaultdict(set)      # method -> what it uses that is newer than MIN
calls = collections.defaultdict(set)     # static initialiser -> the build tools' own wrappers of newer calls
guarded = set()                          # static initialisers that look at the system's version themselves
arrays = collections.defaultdict(set)    # the app's own methods -> arrays of newer classes made there
methods = 0
with zipfile.ZipFile(apk) as z, tempfile.TemporaryDirectory(dir=os.path.expanduser('~/.cache')) as tmp:
    for dex in (n for n in z.namelist() if re.fullmatch(r'classes\d*\.dex', n)):
        path = z.extract(dex, tmp)
        dump = subprocess.Popen([newest('build-tools') + '/dexdump', '-d', path], stdout=subprocess.PIPE, text=True, errors='replace')
        cur = ''; watched = asked = False      # asked: this method has looked at the system's version already
        for line in dump.stdout:
            if '|[' in line:
                m = re.search(r'\|\[[0-9a-f]+\] (\S+?):', line)
                if m:
                    cur = m[1]; methods += 1; asked = False
                    watched = cur.endswith('.<clinit>') or 'ApiModelOutline' in name(cur.rpartition('.')[0])
                continue
            if '|' not in line: continue
            if 'Build$VERSION;.SDK_INT' in line: asked = True; guarded.add(cur)
            m = re.search(r'new-array(?:/range)?\b.*?\[+L((?:android|java)/[\w/$]+);', line)
            if m and not asked and since.get(m[1], 1) > MIN and name(cur.rpartition('.')[0]).startswith('ink.'): arrays[cur].add((since[m[1]], m[1]))
            if not watched: continue
            for c, member, sig in ref.findall(line.split('|', 1)[1]):
                if c.startswith(('android/', 'java/')):
                    key = c + '.' + member + (sig if sig.startswith('(') else '') if member else c
                    level = max(since.get(c, 1), since.get(key, 1))
                    if level > MIN: uses[cur].add((level, key if since.get(c, 1) <= MIN else c))
                elif member and cur.endswith('.<clinit>'): calls[cur].add(c.replace('/', '.') + '.' + member)
        if dump.wait(): sys.exit('dexdump 出错。')
if methods < 1000 or not since: sys.exit(f'只读到 {methods} 个方法，检查没有生效。')
for start, wrapped in calls.items():
    for w in wrapped:
        if 'ApiModelOutline' in name(w.rpartition('.')[0]): uses[start] |= uses.get(w, set())
bad = [(c, sorted(u)) for m, u in uses.items() if m.endswith('.<clinit>') and u for c in [name(m[:-9])]
       if not re.search(r'(Api|Impl)\d\d$', c) and (m not in guarded or c.startswith('ink.'))]
for c, u in sorted(bad): print(f'{c} 初始化时用到 ' + '，'.join(f'{k.replace("/", ".")}（API {v}）' for v, k in u), file=sys.stderr)
made = [(name(m.rpartition('.')[0]), sorted(u)) for m, u in arrays.items() if not m.endswith('.<clinit>')]
for c, u in sorted(made): print(f'{c} 建了数组 ' + '，'.join(f'{k.replace("/", ".")}（API {v}）' for v, k in u), file=sys.stderr)
root = pathlib.Path(__file__).resolve().parent.parent / 'android'
inside = re.compile(r'\b(?:remember|lazy)(?:\([^{}]*\))?\s*\{\s*if \([^{}]*\)[^{}]*(?:\{[^{}]*RuntimeShader\(|RuntimeShader\()')
newer = re.compile(r'\bBlendMode\.(?:Multiply|ColorDodge|ColorBurn|Hardlight|Softlight|Difference|Exclusion|Hue|Saturation|Color|Luminosity)\b')
wrong = 0
for f in sorted(root.glob('**/src/main/**/*.kt')):
    text = f.read_text(encoding='utf8')
    for n, line in enumerate(text.splitlines(), 1):
        if newer.search(line) and 'SDK_INT' not in line and 'android.graphics.BlendMode' not in line:
            wrong += 1; print(f'{f.relative_to(root)}:{n} 安卓 10 之前没有这种混合模式', file=sys.stderr)
    for m in inside.finditer(text):
        wrong += 1; print(f'{f.relative_to(root)}:{text.count(chr(10), 0, m.start()) + 1} 条件写在了 remember 或 lazy 里面，取出的 null 在旧系统上会崩溃', file=sys.stderr)
print(f'旧系统检查：{methods} 个方法，{len(bad) + len(made) + wrong} 处问题')
sys.exit(bool(bad or made or wrong))

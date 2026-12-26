"""What can be there after a power failure, on this kernel's ext4 with its default options: python3 power.py DIR SLOW ROUNDS STATES
Runs small scenarios on the disk of disk.py, then makes disks that a power failure could have left, mounts each and looks.
The rule for such a disk, at any moment: a write that was answered before a flush came, and that flush was answered: there. Any other
write that had come: each 4096 bytes of it there or not, drawn. (So a block isn't torn, which some disks may do.)"""
import collections, os, pickle, random, shutil, subprocess, sys, time

d, slow, rounds, states = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4]); here = os.path.dirname(os.path.abspath(__file__))
os.makedirs(d); os.chdir(d)
for p in 'fuse', 'm', 'look': os.mkdir(p)
def sh(*a): return subprocess.run(a, check=True, capture_output=True, text=True).stdout.strip()
def put(p, b, how=os.O_CREAT | os.O_TRUNC, sync=False):
    f = os.open(p, os.O_WRONLY | how, 0o600); os.write(f, b)
    if sync: os.fsync(f)
    os.close(f)
def disk(img):
    p = subprocess.Popen([sys.executable, here + '/disk.py', img, 'fuse', 'log', slow], stdout=subprocess.PIPE, text=True); p.stdout.readline(); return p

os.truncate(os.open('img', os.O_CREAT | os.O_RDWR), 48 << 20)
sh('mkfs.ext4', '-q', '-b', '4096', '-E', 'lazy_itable_init=0,lazy_journal_init=0', 'img')
sh('mount', '-o', 'loop', 'img', 'm'); O, N = b'O', b'N'
for r in range(rounds):
    for n, k in ('over', 12288), ('repl', 10000), ('replsync', 10000), ('trunc', 10000), ('tail', 2500), ('cut', 10000), ('gone', 10000), ('mark', 4096), ('noted', 4096):
        put(f'm/{n}{r}', O * k)
os.mkdir('m/x'); os.mkdir('m/y')
for r in range(rounds): put(f'm/x/move{r}', O * 100)
sh('umount', 'm'); shutil.copy('img', 'base')

p = disk('img'); loop = sh('losetup', '-f', '--show', '--direct-io=on', 'fuse/disk'); sh('mount', loop, 'm'); os.sync(); begin = time.monotonic(); synced = {}
for r in range(rounds):
    w = lambda n: f'm/{n}{r}'
    put(w('new'), N * 10000)
    put(w('over'), N * 12288, 0)
    put(w('repl-tmp'), N * 10000); os.rename(w('repl-tmp'), w('repl'))
    put(w('trunc'), N * 10000, os.O_TRUNC)
    put(w('make-tmp'), N * 10000); os.rename(w('make-tmp'), w('make'))
    put(w('tail'), N * 2500, os.O_APPEND)
    f = os.open(w('cut'), os.O_RDWR); os.ftruncate(f, 100); os.ftruncate(f, 10000); os.close(f)
    os.unlink(w('gone'))
    os.rename(f'm/x/move{r}', f'm/y/move{r}')
    put(w('mark'), N * 4096, 0); put(w('mark-after'), b'')
    put(w('first'), b''); put(w('second'), b'')
    if r % 3 == 2:
        put(w('noted'), N * 4096, 0, True); synced['noted', r] = time.monotonic()
        put(w('synced'), N * 10000, sync=True); synced['synced', r] = time.monotonic()
        put(w('replsync-tmp'), N * 10000, sync=True); os.rename(w('replsync-tmp'), w('replsync'))
    time.sleep(1.3)
time.sleep(37); os.sync(); sh('umount', 'm'); sh('losetup', '-d', loop); time.sleep(.5); sh('umount', 'fuse'); p.wait()

log = pickle.load(open('log', 'rb')); random.seed(2); seen = collections.defaultdict(collections.Counter); refused = 0
times = [e[1] for e in log if e[1] > begin] + [e[2] for e in log if e[1] > begin]
def what(p):
    try: b = open('look/' + p, 'rb').read()
    except FileNotFoundError: return 'no such name'
    if not b: return 'empty'
    names = {0: 'zeros', 78: 'new', 79: 'old'}; out = []
    i = 0
    while i < len(b):
        j = i
        while j < len(b) and b[j] == b[i]: j += 1
        out.append(f'{names.get(b[i], "OTHER")} {j - i}'); i = j
    return ', '.join(out)
base = open('base', 'rb').read()
for s in range(states):
    cut = random.choice(times) + 1e-6; have = [e for e in log if e[1] <= cut]; chance = random.choice((0, .5, .9, 1))
    flush = max((e[1] for e in have if e[0] == 'f' and e[2] <= cut), default=0); state = bytearray(base)
    for e in have:
        if e[0] == 'w':
            for i in range(0, len(e[4]), 4096):
                if (e[2] or 1e18) < flush or random.random() < chance: state[e[3] + i:e[3] + i + len(e[4][i:i + 4096])] = e[4][i:i + 4096]
    open('state', 'wb').write(state)
    if subprocess.run(['mount', '-o', 'loop', 'state', 'look'], capture_output=True).returncode: refused += 1; continue
    for r in range(rounds):
        q = lambda n: what(f'{n}{r}')
        for n in 'new', 'over', 'repl', 'trunc', 'tail', 'cut', 'gone', 'make': seen[n][q(n)] += 1
        if r % 3 == 2: seen['replsync'][q('replsync')] += 1
        seen['make: names'][f'tmp {"there" if q("make-tmp") != "no such name" else "not there"}, made {"there" if q("make") != "no such name" else "not there"}'] += 1
        seen['move x to y'][f'x {"there" if what(f"x/move{r}") != "no such name" else "not there"}, y {"there" if what(f"y/move{r}") != "no such name" else "not there"}'] += 1
        seen['mark, then make mark-after'][q('mark') + (' and mark-after is there' if q('mark-after') != 'no such name' else ' and no mark-after')] += 1
        seen['make first, then second'][f'first {"there" if q("first") != "no such name" else "not there"}, second {"there" if q("second") != "no such name" else "not there"}'] += 1
        if ('synced', r) in synced and synced['synced', r] < cut:
            seen['mark-after, never synced itself, power lost after the fsync of synced returned']['there' if q('mark-after') != 'no such name' else 'not there'] += 1
        for n in 'noted', 'synced':
            if (n, r) in synced:
                a = q(n); after = synced[n, r] < cut; seen[f'{n}, power lost {"after" if after else "before"} fsync returned'][a] += 1
    sh('umount', 'look')
print(f'{os.uname().release}, writes answered within {slow} s; {len(log)} writes and flushes; {states} disks, {refused} refused by mount; {rounds} rounds each')
for n, c in seen.items():
    print(n)
    for a, k in c.most_common(): print(f'  {k:6}  {a}')

"""A disk that keeps a log: one file, `disk`, in a FUSE directory, for a loop device to sit on.
Every write and every flush is logged with the time it came and the time it was answered. Speaks the kernel's FUSE protocol itself
(include/uapi/linux/fuse.h, the numbers only), so nothing needs installing. python3 disk.py IMAGE MOUNTPOINT LOG [SECONDS]
With SECONDS, a write is answered after a random time up to that, others overtaking it: a slow disk that has many writes under way."""
import ctypes, heapq, os, pickle, random, select, struct, sys, time

image, where, logfile = sys.argv[1:4]; slow = float(sys.argv[4]) if len(sys.argv) > 4 else 0; random.seed(1)
back = os.open(image, os.O_RDWR); size = os.fstat(back).st_size
dev = os.open('/dev/fuse', os.O_RDWR)
libc = ctypes.CDLL(None, use_errno=True)
if libc.mount(b'disk', where.encode(), b'fuse', 0, b'fd=%d,rootmode=40000,user_id=0,group_id=0,allow_other' % dev):
    raise OSError(ctypes.get_errno(), 'mount')
print('ready', flush=True)
late = []  # writes not answered yet: when, unique, the answer, the entry of the log
log = []  # ('w', came, answered, offset, bytes) or ('f', came, answered)

def attr(node):
    mode, length = (0o40755, 0) if node == 1 else (0o100600, size)
    return struct.pack('<QQQQQQIIIIIIIIII', node, length, (length + 511) // 512, 0, 0, 0, 0, 0, 0, mode, 1, 0, 0, 0, 4096, 0)

LOOKUP, FORGET, GETATTR, SETATTR, OPEN, READ, WRITE, STATFS, RELEASE, FSYNC, FLUSH, INIT, OPENDIR, RELEASEDIR, DESTROY = 1, 2, 3, 4, 14, 15, 16, 17, 18, 20, 25, 26, 27, 29, 38
def answer(all=False):
    while late and (all or late[0][0] <= time.monotonic()):
        _, u, out, e = heapq.heappop(late); e[2] = time.monotonic(); os.write(dev, struct.pack('<IiQ', 16 + len(out), 0, u) + out)

while True:
    if late:
        select.select([dev], [], [], max(0, late[0][0] - time.monotonic())); answer()
        if not select.select([dev], [], [], 0)[0]: continue
    try: m = os.read(dev, (1 << 20) + 65536)
    except OSError as e:
        if e.errno == 19: break  # unmounted
        if e.errno in (2, 4): continue
        raise
    _, op, unique, node = struct.unpack_from('<IIQQ', m); body = m[40:]; came = time.monotonic(); err, out = 0, b''
    if op == INIT:
        major, minor, ahead, flags = struct.unpack_from('<IIII', body)
        out = struct.pack('<IIIIHHIIHHIII', 7, 31, ahead, flags & ((1 << 5) | (1 << 22)), 12, 12, 1 << 20, 1, 256, 0, 0, 0, 0) + bytes(20)
    elif op == LOOKUP:
        if node == 1 and body.rstrip(b'\0') == b'disk': out = struct.pack('<QQQQII', 2, 0, 3600, 3600, 0, 0) + attr(2)
        else: err = -2
    elif op in (GETATTR, SETATTR): out = struct.pack('<QII', 3600, 0, 0) + attr(node)
    elif op == OPEN: out = struct.pack('<QII', 1, 1, 0)  # direct: nothing is kept in a cache above us
    elif op == OPENDIR: out = struct.pack('<QII', 1, 0, 0)
    elif op == READ:
        _, off, n = struct.unpack_from('<QQI', body); out = os.pread(back, n, off)
    elif op == WRITE:
        _, off, n = struct.unpack_from('<QQI', body); data = body[40:40 + n]; os.pwrite(back, data, off); out = struct.pack('<II', n, 0)
    elif op == STATFS: out = struct.pack('<QQQQQIIII', 1 << 20, 1 << 20, 1 << 20, 9, 9, 4096, 255, 4096, 0) + bytes(24)
    elif op in (RELEASE, FSYNC, FLUSH, RELEASEDIR, DESTROY): pass
    elif op == FORGET or op == 42 or op == 36: continue
    else: err = -38
    if op == WRITE:
        e = ['w', came, None, off, data]; log.append(e); heapq.heappush(late, (came + random.random() * slow, unique, out, e)); answer(); continue
    if op == FSYNC: log.append(['f', came, time.monotonic()])
    os.write(dev, struct.pack('<IiQ', 16 + len(out), err, unique) + out)
pickle.dump(log, open(logfile, 'wb'))

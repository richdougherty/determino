#!/usr/bin/env python3
"""Three TCP programs whose outcome hangs on who is faster, on one machine. python3 turns.py [rounds]"""
import collections, errno, socket, struct, sys, threading
rounds = int(sys.argv[1]) if len(sys.argv) > 1 else 3000

def name(f, *a):
    try:
        return f(*a)
    except OSError as e:
        return errno.errorcode[e.errno]

listener = socket.socket(); listener.bind(("127.0.0.1", 0)); listener.listen(8)
def pair():
    a = socket.create_connection(listener.getsockname()); b, _ = listener.accept(); a.settimeout(5); b.settimeout(5)
    return a, b
def reset(s):
    s.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0)); s.close()
def to_the_end(s):
    n = 0
    while True:
        r = name(s.recv, 9)
        if isinstance(r, str): return f"{n}, {r}"
        if not r: return f"{n}, end"
        n += len(r)

def cut_stream():
    a, b = pair(); out = []
    b.send(b"12")
    w = threading.Thread(target=lambda: out.append(name(a.send, b"x")))
    c = threading.Thread(target=lambda: reset(b))
    c.start(); w.start(); r = to_the_end(a); w.join(); c.join(); a.close()
    return f"read {r}; wrote {out[0]}"

def close_with_unread():
    a, b = pair()
    w = threading.Thread(target=lambda: a.send(b"x")); w.start()
    b.send(b"123"); b.close(); w.join()
    r = to_the_end(a); a.close()
    return "read " + r

def overtaken():
    a, b = pair(); c, d = pair()
    b.setblocking(False); d.setblocking(False)
    w = threading.Thread(target=lambda: (a.send(b"1"), c.send(b"2"))); w.start()
    while isinstance(r := name(d.recv, 1), str): pass
    s = name(b.recv, 1); w.join()
    for x in (a, b, c, d): x.close()
    return "second there, first " + ("there" if s == b"1" else str(s))

for p in (cut_stream, close_with_unread, overtaken):
    print(p.__name__, dict(collections.Counter(p() for _ in range(rounds))))

"""Summarises `jfr print --events jdk.ObjectAllocationSample` output: what is allocated, and where, by sampled weight.

Each sample is attributed to its class and to the first frame in nz.rd.determino (with the frames between it and the
allocation), so a JDK collection growing shows who grew it.
"""
import collections
import re
import sys

events = open(sys.argv[1]).read().split("jdk.ObjectAllocationSample")[1:]
by_class, by_site, by_alloc = collections.Counter(), collections.Counter(), collections.Counter()
total = 0
for e in events:
    w = re.search(r"weight = ([\d.]+) (bytes|kB|MB|GB)", e)
    c = re.search(r"objectClass = ([\w.$\[\]]+)", e)
    frames = re.findall(r"^\s+([\w.$<>]+)\(.*?line: (\d+)", e, re.M)
    if not (w and c and frames):
        continue
    weight = float(w.group(1)) * {"bytes": 1, "kB": 1024, "MB": 1 << 20, "GB": 1 << 30}[w.group(2)]
    total += weight
    by_class[c.group(1)] += weight
    by_alloc[f"{frames[0][0]}:{frames[0][1]}"] += weight
    for i, (f, l) in enumerate(frames):
        if "nz.rd.determino" in f:
            by_site[f"{f}:{l}" + (f" ({frames[i - 1][0].rsplit('.', 2)[-2]}.{frames[i - 1][0].rsplit('.', 1)[-1]})" if i else "")] += weight
            break
print(f"sampled weight: {total / (1 << 20):.0f} MB")
for title, counter in (("by class", by_class), ("by first determino frame", by_site), ("by allocating frame", by_alloc)):
    print(f"-- {title} --")
    for k, v in counter.most_common(25):
        print(f"{100 * v / max(1, total):5.1f}% {k}")

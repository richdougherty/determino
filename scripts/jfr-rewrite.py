"""Where rewriting's time or allocation goes: inclusive and self shares of the frames under the rewriter.

    jfr print --stack-depth 256 --events jdk.ExecutionSample rec.jfr > cpu.txt
    python3 scripts/jfr-rewrite.py cpu.txt [ROOT] [N]
    jfr print --stack-depth 256 --events jdk.ObjectAllocationSample rec.jfr > alloc.txt
    python3 scripts/jfr-rewrite.py alloc.txt [ROOT] [N]      # weighted by bytes; also by allocated class

ROOT (default SiteRewriter.rewrite) is a frame name: only events with it on the stack count, and inclusive shares are of
frames above it. Unlike jfr-top.py, start-up is kept: rewriting is start-up. Pair it with scripts/rewrite-bench.sh.
"""
import collections
import re
import sys

text = open(sys.argv[1]).read()
root = sys.argv[2] if len(sys.argv) > 2 else "SiteRewriter.rewrite"
n = int(sys.argv[3]) if len(sys.argv) > 3 else 30
alloc = "jdk.ObjectAllocationSample" in text[:2000] or "weight =" in text[:5000]
events = re.split(r"^jdk\.\w+ \{", text, flags=re.M)[1:]
inc, self_, cls = collections.Counter(), collections.Counter(), collections.Counter()
total = 0
for e in events:
    frames = re.findall(r"^\s+([\w.$<>]+)\(", e, re.M)
    idx = [i for i, f in enumerate(frames) if root in f]
    if not idx:
        continue
    w = 1
    if alloc:
        m = re.search(r"weight = ([\d.]+) (\w+)", e)
        if m:
            w = float(m.group(1)) * {"bytes": 1, "kB": 1e3, "MB": 1e6, "GB": 1e9}.get(m.group(2), 1)
        c = re.search(r"objectClass = ([\w.$\[\]]+)", e)
        if c:
            cls[c.group(1)] += w
    total += w
    self_[frames[0]] += w
    for f in set(frames[: idx[-1]]):
        inc[f] += w
unit = "bytes" if alloc else "samples"
print(f"{total:.0f} {unit} under {root}")
print("-- inclusive")
for f, c in inc.most_common(n):
    print(f"{100 * c / total:5.1f}% {f}")
print("-- self")
for f, c in self_.most_common(n):
    print(f"{100 * c / total:5.1f}% {f}")
if cls:
    print("-- allocated class")
    for f, c in cls.most_common(15):
        print(f"{100 * c / total:5.1f}% {f}")

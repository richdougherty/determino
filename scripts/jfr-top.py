"""Summarises `jfr print --events jdk.ExecutionSample` output: the hottest frames, inclusive and self, after start-up.

Print it with deep stacks (`jfr print --stack-depth 128 ...`): jfr keeps 5 frames by default, and a caller deeper than
that (class loading under a step, say) is missing from the inclusive shares; across the quick suite, rewriting showed as
8% with 5 frames and 32% with all of them.

Start-up (class rewriting, the first runs) is left out: samples before the first second in which no ASM frame shows.
"""
import collections
import re
import sys

events = open(sys.argv[1]).read().split("jdk.ExecutionSample")[1:]
parsed = []
for e in events:
    t = re.search(r"startTime = (\d+):(\d+):(\d+)", e)
    frames = re.findall(r"^\s+([\w.$<>]+)\(.*?line: (\d+)", e, re.M)
    if t and frames:
        parsed.append((int(t.group(1)) * 3600 + int(t.group(2)) * 60 + int(t.group(3)), frames, e))
by_second = collections.defaultdict(lambda: [0, 0])
for sec, frames, e in parsed:
    by_second[sec][0] += 1
    by_second[sec][1] += "org.objectweb.asm" in e
start = min(by_second) if by_second else 0
for sec in sorted(by_second):
    if by_second[sec][1] == 0:
        start = sec
        break
steady = [(f, e) for sec, f, e in parsed if sec >= start]
incl, self_ = collections.Counter(), collections.Counter()
for frames, _ in steady:
    self_[frames[0][0]] += 1
    for name in {f for f, _ in frames}:
        incl[name] += 1
n = max(1, len(steady))
print(f"samples after start-up: {len(steady)} of {len(parsed)}")
print("-- inclusive (nz.rd.determino) --")
for name, c in [(k, v) for k, v in incl.most_common(400) if "nz.rd" in k][:30]:
    print(f"{100 * c / n:5.1f}% {name}")
print("-- self --")
for name, c in self_.most_common(20):
    print(f"{100 * c / n:5.1f}% {name}")
# With more arguments: who calls each named frame, by the next few frames up the stack.
for target in sys.argv[2:]:
    callers = collections.Counter()
    for frames, _ in steady:
        for i, (f, _) in enumerate(frames):
            if f == target:
                callers[" < ".join(f"{g}:{l}" for g, l in frames[i + 1:i + 4])] += 1
                break
    print(f"-- callers of {target} --")
    for chain, c in callers.most_common(12):
        print(f"{100 * c / n:5.1f}% {chain}")

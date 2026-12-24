#!/usr/bin/env python3
"""Lists the slowest test methods of the last run, from surefire's reports: where to look for a superlinear cost.

    scripts/slow-tests.py          # the top 25 across modules
    scripts/slow-tests.py 50       # the top 50

A method far slower than its runs suggest (seconds a run) is worth a profile: rerun it alone with
-DargLine=-XX:StartFlightRecording=filename=t.jfr,settings=<a .jfc> and read it with scripts/jfr-top.py.
"""
import glob, os, sys
import xml.etree.ElementTree as ET

top = int(sys.argv[1]) if len(sys.argv) > 1 else 25
root = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
rows = []
for f in glob.glob(os.path.join(root, "*", "target", "surefire-reports", "TEST-*.xml")):
    for tc in ET.parse(f).getroot().iter("testcase"):
        rows.append((float(tc.get("time", "0") or 0), tc.get("classname", "").rsplit(".", 1)[-1] + "." + tc.get("name", "")))
rows.sort(reverse=True)
total = sum(t for t, _ in rows)
print(f"{len(rows)} test methods, {total:.0f} s in all (across forks)")
for t, n in rows[:top]:
    print(f"{t:8.1f} s  {n}")

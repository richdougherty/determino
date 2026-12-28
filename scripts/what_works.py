#!/usr/bin/env python3
"""Writes docs/features.md from docs/features.toml, docs/software.md from docs/software.toml, and the table in the README from both. With --check: are they up to date?"""
import pathlib
import re
import sys
import tomllib

ROOT = pathlib.Path(__file__).resolve().parent.parent
DOCS = ROOT / "docs"
MARKS = {"done": "✅", "part": "🟡", "todo": "⬜", "untried": "❔", "out": "➖"}
WORDS = {"done": "done", "part": "in part", "todo": "not started", "untried": "not tried", "out": "out of scope"}
IN_README = ["Java versions", "JVMs", "Processors and memory models", "Operating systems"]


def read(name):
    return tomllib.loads((DOCS / name).read_text(encoding="utf-8"))


def split(text, statuses):
    status, _, note = text.partition(": ")
    if status not in statuses:
        raise SystemExit(f"no such status: {text}")
    return status, note


def anchor(title):
    return "#" + re.sub(r"[^a-z0-9-]", "", title.lower().replace(" ", "-"))


areas = {}
features = read("features.toml")
for title, items in features["areas"].items():
    about = items.pop("about", None)
    areas[title] = about, [(name, *split(text, MARKS)) for name, text in items.items()]
software = read("software.toml")
clusters = software.pop("clusters")
libraries = {title: [(name, *split(text, ["runs", "steered", "todo"])) for name, text in items.items()] for title, items in software.items()}
every = [item for items in libraries.values() for item in items]
if len({name for name, _, _ in every}) < len(every):
    raise SystemExit("software.toml: a name is there twice")
work = sum(status != "todo" for _, status, _ in every)
steered = sum(status == "steered" for _, status, _ in every)
written = "<!-- Written by scripts/what_works.py from {}. -->"


def row(title, link, counts):
    return f"| [{title}]({link}) | " + " | ".join(str(n or "") for n in counts) + " |"


page = ["# What works, and what is still to do", "", written.format("features.toml"), "",
        "**Done** means that a Java program can be led through what it could meet there, and that programs which use it gave what a real JVM gives, or what "
        "the documents say. If a script has to act as the other side, that counts. It doesn't mean that no fault is left. What isn't there stops the run "
        "by its name, or is told under [what isn't emulated](reference/limits.md).", "",
        "| | " + " | ".join(f"{MARKS[s]} {WORDS[s]}" for s in MARKS) + " |", "|---|" + "---|" * len(MARKS)]
for title, (_, items) in areas.items():
    page.append(row(title, anchor(title), [sum(status == s for _, status, _ in items) for s in MARKS]))
    if title == IN_README[-1]:
        page.append(row("Libraries and applications", "software.md", [work, 0, len(every) - work, 0, 0]))
page += ["", "## What comes next", "", "In this order, as planned today.", ""]
page += [f"- [x] {r['what']} ({r['in']})" if "in" in r else f"- [ ] {r['what']}" for r in features["roadmap"]]
for title, (about, items) in areas.items():
    page += ["", f"## {title}", ""] + ([about, ""] if about else []) + ["| | | |", "|---|---|---|"]
    page += [f"| {MARKS[status]} | {name} | {note} |" for name, status, note in items]

shelf = ["# Software that runs", "", written.format("software.toml"), "",
         f"**{work}** libraries and applications work, in the versions named here. Most run a small program of everyday use, which prints what it prints on a "
         f"real JVM. For **{steered}**, in bold, tests steer the library into a rare moment too.", "",
         "A small program says little about all of a library, and no library's own test suite has been run whole yet. "
         "[What works, and what is still to do](features.md) has the rest.", "", "| | |", "|---|---|"]
for title, items in libraries.items():
    names = [(f"**{name}**" if status == "steered" else name) + (f" {note}" if note else "") for name, status, note in items if status != "todo"]
    shelf.append(f"| {title} | {', '.join(names)} |")
shelf += ["", "## Not yet", "", "| | |", "|---|---|"] + [f"| {name} | {note} |" for name, status, note in every if status == "todo"]
shelf += ["", "## Several machines", "", clusters.strip()]

short = ["| | " + " | ".join(f"{MARKS[s]} {WORDS[s]}" for s in ("done", "part", "todo")) + " |", "|---|---|---|---|"]
for title in IN_README:
    items = areas[title][1]
    short.append(f"| [{title}](docs/features.md{anchor(title)}) | "
                 + " | ".join(", ".join(n for n, s, _ in items if s == wanted) for wanted in ("done", "part", "todo")) + " |")
short.append(f"| [Libraries and applications](docs/software.md) | {work}, among them Spring Boot, Kafka, Netty and Hibernate; tests steer {steered} of them into rare moments | | "
             f"{', '.join(name for name, status, _ in every if status == 'todo')} |")

readme = (ROOT / "README.md").read_text(encoding="utf-8")
between = re.compile(r"(<!-- what works: .*? -->\n)(.*?)(<!-- end -->)", re.S)
if not between.search(readme):
    raise SystemExit("README.md: no place for the table")
pages = {DOCS / "features.md": "\n".join(page) + "\n", DOCS / "software.md": "\n".join(shelf) + "\n",
         ROOT / "README.md": between.sub(lambda m: m[1] + "\n".join(short) + "\n" + m[3], readme)}
for path, text in pages.items():
    if "--check" not in sys.argv:
        path.write_text(text, encoding="utf-8", newline="\n")
    elif path.read_text(encoding="utf-8") != text:
        raise SystemExit(f"{path.name} isn't what its list says: run python3 scripts/what_works.py")

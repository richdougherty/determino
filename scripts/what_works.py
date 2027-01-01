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
        "**Done** means that a Java program can be driven through what it could encounter there, and that programs using it behaved as on a real JVM or as the "
        "documentation says. If a script has to act as the other side, that counts. It does not mean no bugs remain. Anything unimplemented stops execution "
        "and names what is missing, or is listed under [what is not emulated](reference/limits.md).", "",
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
         f"**{work}** libraries and applications work, in the versions listed here. Most run a small everyday program, printing the same output as on a "
         f"real JVM. For **{steered}** (in bold), tests also steer the library into a rare moment.", "",
         "A small program tells you little about a library as a whole, and no library's own test suite has been run in full yet. "
         "See [What works, and what is still to do](features.md) for the rest.", "",
         "The programs are in [tests/libraries](../tests/libraries/libraries.txt). `scripts/library_programs.py NAME` downloads what one of them needs, "
         "runs it on a real JVM and in determino, and compares the output. The nightly workflow runs all of them on JDK 21 and 25 and on Semeru 21 and 25, "
         "whose JVM is OpenJ9. On JDK 21 each program also runs twice in determino, which must print the same after the same number of steps.", "", "| | |", "|---|---|"]
for title, items in libraries.items():
    names = [(f"**{name}**" if status == "steered" else name) + (f" {note}" if note else "") for name, status, note in items if status != "todo"]
    shelf.append(f"| {title} | {', '.join(names)} |")
if later := [f"| {name} | {note} |" for name, status, note in every if status == "todo"]:
    shelf += ["", "## Not yet", "", "| | |", "|---|---|"] + later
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

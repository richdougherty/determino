#!/usr/bin/env python3
"""licences.py DIRECTORY: puts there what a package with determino's compiled library has to have beside it: our licence and
notice, and those of all that is linked in."""

import json
import pathlib
import shutil
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
OURS = {"determino", "determino-python", "determino-java"}


def cargo(*arguments):
    return subprocess.run(["cargo", *arguments, "--locked"], cwd=ROOT, check=True, capture_output=True, text=True).stdout


def linked():
    """Names and versions, on any system. What only helps to build isn't in the library."""
    tree = cargo("tree", "--workspace", "-e", "normal,no-proc-macro", "--prefix", "none", "--target", "all", "--format", "{p}")
    return {tuple(line.split()[:2]) for line in tree.splitlines() if line.strip()}


def text(directory):
    """Its own words, if it has a licence that wants them passed on."""
    for name in ("LICENSE-MIT", "LICENSE", "LICENSE-APACHE"):
        if (directory / name).is_file():
            return (directory / name).read_text(encoding="utf-8").strip()
    return "Under the Apache License 2.0: the text is in LICENSE."


def main(to):
    to = pathlib.Path(to)
    to.mkdir(parents=True, exist_ok=True)
    for path in [ROOT / "LICENSE", ROOT / "NOTICE", *sorted((ROOT / "licenses").iterdir())]:
        shutil.copyfile(path, to / path.name)
    wanted = linked()
    parts = [
        "The compiled library has these in it, beside Rust's standard library (https://github.com/rust-lang/rust, "
        "MIT or Apache-2.0)."
    ]
    for p in sorted(json.loads(cargo("metadata", "--format-version", "1"))["packages"], key=lambda p: p["name"]):
        if (p["name"], "v" + p["version"]) in wanted and p["name"] not in OURS:
            where = p["repository"] or f"https://crates.io/crates/{p['name']}"
            head = f"{p['name']} {p['version']} ({p['license']}), {where}"
            parts.append(f"{head}\n\n{text(pathlib.Path(p['manifest_path']).parent)}")
    line = "\n\n" + "-" * 80 + "\n\n"
    (to / "linked.txt").write_text(line.join(parts) + "\n", encoding="utf-8")


main(*sys.argv[1:])

#!/usr/bin/env python3
"""Which part of the library may use which: from the bottom up, each only what is below it.

Between crates (`crates/`) Cargo sees to that. Within the main one, `crates/guest` and `crates/jvm` this does: it goes
through the paths that begin with `crate::` and stops at each use of a part above. Those that there are already stand in KNOWN, with how many: a
number may go down and then stays down.

It also stops at code that compares the number of a JDK's version: what differs between versions has a name in
`crates/jvm/src/jvm/version.rs`.
"""
import collections
import pathlib
import re
import sys

# From the bottom up. Those in one line may use each other.
LAYERS = [
    ["shared", "random", "zip"],  # crates/base
    ["memory"],  # crates/memory
    ["disk"],  # crates/disk
    ["quirks"],  # crates/guest
    ["guest"],
    ["net"],
    ["jvm"],  # crates/jvm
    ["compiler"],
    ["os"],
    ["world", "step"],
    ["drive"],
    ["jdwp", "host", "runtime"],
]
KNOWN = {
    ("drive", "host"): 2,
    ("world", "runtime"): 1,
}

ROOT = pathlib.Path(__file__).parent.parent
SOURCES = [ROOT / "crates/guest/src", ROOT / "crates/jvm/src", ROOT / "src"]
LEVEL = {name: level for level, names in enumerate(LAYERS) for name in names}


def uses():
    """How many lines of each part name each other part. What is in a comment isn't a use, nor what only tests do."""
    found = collections.Counter()
    for source, file in [(s, f) for s in SOURCES for f in sorted(s.rglob("*.rs"))]:
        part = file.relative_to(source).parts[0].removesuffix(".rs")
        if part in ("lib", "main"):
            continue
        if part not in LEVEL:
            sys.exit(f"{file}: `{part}` has no layer in {__file__}")
        text = re.sub(r"//.*", "", file.read_text(encoding="utf-8")).split("#[cfg(test)]\nmod tests {")[0]
        for line in text.splitlines():
            for name in set(re.findall(r"\bcrate::(\w+)", line)) - {part}:
                found[part, name] += 1
    return found


NUMBERS = re.compile(r"version\.0 *(==|!=|[<>])|(==|!=|[<>]=?) *Version\(|match [\w.()]*version\.0\b")


def comparisons():
    """Where the number of a version is compared outside the file for it. Tests may."""
    for source, file in [(s, f) for s in SOURCES for f in sorted(s.rglob("*.rs"))]:
        if file.name == "version.rs":
            continue
        text = re.sub(r"//.*", "", file.read_text(encoding="utf-8")).split("#[cfg(test)]\nmod tests {")[0]
        for number, line in enumerate(text.splitlines(), 1):
            if NUMBERS.search(line):
                yield f"{file.relative_to(ROOT)}:{number}: {line.strip()}"


def main():
    upwards = {pair: n for pair, n in uses().items() if LEVEL.get(pair[1], -1) > LEVEL[pair[0]]}
    if "--print" in sys.argv:
        for (part, above), n in sorted(upwards.items()):
            print(f'    ("{part}", "{above}"): {n},')
        return
    wrong = []
    for pair in sorted(upwards.keys() | KNOWN.keys()):
        there, known = upwards.get(pair, 0), KNOWN.get(pair, 0)
        if there > known:
            wrong.append(f"`{pair[0]}` uses `{pair[1]}`, which is above it, in {there} lines; {known} are known")
        elif there < known:
            wrong.append(f"`{pair[0]}` uses `{pair[1]}` in {there} lines only: write that into KNOWN, so that it stays")
    if wrong:
        sys.exit("\n".join(wrong) + f"\nThe layers are in {__file__}.")
    if numbers := list(comparisons()):
        sys.exit("\n".join(numbers) + "\nGive what differs a name in crates/jvm/src/jvm/version.rs.")


if __name__ == "__main__":
    main()

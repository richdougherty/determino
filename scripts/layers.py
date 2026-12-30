#!/usr/bin/env python3
"""Which part of the library may use which: from the bottom up, each only what is below it.

Between crates (`crates/`) Cargo sees to that. Within the main one this does: it goes through the paths that begin with
`crate::` in `src` and stops at each use of a part above. Those that there are already stand in KNOWN, with how many: a
number may go down and then stays down.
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
    ["quirks"],
    ["guest"],
    ["net"],
    ["os"],
    ["jvm"],
    ["compiler"],
    ["world", "step"],
    ["drive"],
    ["jdwp", "outside"],
]
KNOWN = {
    ("drive", "outside"): 2,
    ("guest", "net"): 3,
    ("guest", "os"): 3,
    ("jvm", "compiler"): 2,
    ("net", "os"): 5,
    ("net", "world"): 1,
    ("os", "compiler"): 1,
    ("os", "jvm"): 17,
    ("quirks", "jvm"): 1,
    ("world", "outside"): 1,
}

SOURCES = pathlib.Path(__file__).parent.parent / "src"
LEVEL = {name: level for level, names in enumerate(LAYERS) for name in names}


def uses():
    """How many lines of each part name each other part. What is in a comment isn't a use, nor what only tests do."""
    found = collections.Counter()
    for file in sorted(SOURCES.rglob("*.rs")):
        part = file.relative_to(SOURCES).parts[0].removesuffix(".rs")
        if part in ("lib", "main"):
            continue
        if part not in LEVEL:
            sys.exit(f"{file}: `{part}` has no layer in {__file__}")
        text = re.sub(r"//.*", "", file.read_text(encoding="utf-8")).split("#[cfg(test)]\nmod tests {")[0]
        for line in text.splitlines():
            for name in set(re.findall(r"\bcrate::(\w+)", line)) - {part}:
                found[part, name] += 1
    return found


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


if __name__ == "__main__":
    main()

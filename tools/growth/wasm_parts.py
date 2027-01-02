#!/usr/bin/env python3
"""What the WebAssembly module's bytes are for, by crate, by module and by subject.

Build the module with its names, list its items with twiggy, and give the list to this:

    CARGO_PROFILE_WASM_STRIP=false cargo build --manifest-path js/Cargo.toml --profile wasm --target wasm32-unknown-unknown
    twiggy top -n 1000000 --format csv target/wasm32-unknown-unknown/wasm/determino_js.wasm > top.csv
    python3 tools/growth/wasm_parts.py top.csv

A function is counted for the first of our own paths in its name, so `drop_in_place<determino_jvm::jvm::Jvm>` is the
JVM's. The methods of one type are together whatever file they stand in, so a subject is also looked for by words in
the names; that finds less than there is. What a subject really costs shows only when it is left out of a build.
"""

import collections
import csv
import re
import sys

# A subject, and what a name that belongs to it has in it.
SUBJECTS = {
    "OpenJ9": r"openj9|j9",
    "POWER, s390x, RISC-V": r"power|s390|riscv",
    "ARM": r"::arm\b|aarch",
    "the compiler": r"::compiler::",
    "Android and dex": r"android|determino_dex|::art\b|::dex\b",
    "Windows": r"windows|ntfs",
    "macOS": r"macos|darwin|kqueue|apfs",
    "JDWP": r"jdwp",
    "DAP": r"::dap\b",
    "TLS, certificates, ciphers": r"crypto|x509|::tls\b",
    "the state viewer": r"drive::state",
    "written and read with serde": r"serde|Serialize|Deserialize|Visitor",
    "file systems": r"determino_disk",
    "XML, regular expressions, converters": r"::xml\b|regex|converters",
}


def main() -> None:
    rows = [(r["Name"], int(r["ShallowSize"])) for r in csv.DictReader(open(sys.argv[1]))]
    # Not in what is published: debug sections and the names themselves.
    rows = [(n, z) for n, z in rows if "debug" not in n and "function names" not in n]
    total = sum(z for _, z in rows)
    by_crate, by_module, by_subject = collections.Counter(), collections.Counter(), collections.Counter()
    for name, size in rows:
        if name.startswith("data"):
            by_crate["(data)"] += size
            continue
        if re.match(r'custom section|type\[|import |export |elem\[|table\[|global\[|memory\[', name) or "section" in name:
            by_crate["(tables and sections)"] += size
            continue
        name = re.sub(r"\[[0-9a-f]{16}\]", "", name)
        own = re.search(r"determino\w*(?:::[A-Za-z_]\w*)+", name)
        path = own.group(0) if own else re.sub(r"^<+(&(mut )?)?(dyn )?", "", name)
        path = [p for p in re.split(r"::", re.match(r"[\w:]*", path).group(0)) if not re.fullmatch(r"h[0-9a-f]{16}", p)]
        by_crate[path[0] if path and path[0] else "(others)"] += size
        by_module["::".join(path[:3])] += size
        for subject, words in SUBJECTS.items():
            if re.search(words, name, re.I):
                by_subject[subject] += size
    print(f"{total:,} bytes without debug sections and names")
    for title, counts, most in (("By crate", by_crate, 14), ("By module or type", by_module, 40), ("By subject", by_subject, 99)):
        print(f"\n{title}")
        for what, size in counts.most_common(most):
            print(f"{size:>11,} {100 * size / total:5.1f} %  {what}")


if __name__ == "__main__":
    main()

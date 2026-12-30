"""The notes of a version's GitHub release: its part of CHANGELOG.md, with links that also work outside the repository.

python3 scripts/release_notes.py v0.98.0
"""

import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
HOME = "https://github.com/richdougherty/determino/blob/"


def notes(tag, changelog):
    version = tag.removeprefix("v")
    part = re.search(rf"^## {re.escape(version)}(?:,[^\n]*)?\n(.*?)(?=^## |\Z)", changelog, re.M | re.S)
    if not part:
        raise SystemExit(f"CHANGELOG.md has no part for {version}")
    changes = re.sub(r"\]\((?!\w+:|#)", f"]({HOME}{tag}/", part[1].strip())
    return (f"{changes}\n\n## Install\n\nDownload the wheel for your system and install it with `pip install FILE`. "
            f"For Java, add `determino.jar` to the test class path; it holds the native libraries of all systems. "
            f"For a browser or Node.js, unpack `determino-js-{version}.tar.gz`. "
            f"Determino reads the class files of a JDK that `JAVA_HOME` points to: see [Install]({HOME}{tag}/README.md#install).\n\n"
            f"[CHANGELOG.md]({HOME}{tag}/CHANGELOG.md) lists the changes of earlier versions.\n")


if __name__ == "__main__":
    tag = sys.argv[1]
    workspace = re.search(r'^version = "([^"]+)"', (ROOT / "Cargo.toml").read_text(encoding="utf-8"), re.M)[1]
    if tag != f"v{workspace}":
        raise SystemExit(f"the tag is {tag}, and Cargo.toml has {workspace}")
    print(notes(tag, (ROOT / "CHANGELOG.md").read_text(encoding="utf-8")), end="")

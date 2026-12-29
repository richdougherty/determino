#!/usr/bin/env python3
"""Writes the screens of docs/guides/debugger-tour.md from the keys that the page names. With --check: are they up to date?

A screen of the page is a line `<!-- screen SESSION: KEYS -->` and the `console` block after it. The keys are pressed
in the session, which goes on from the screen before it, and the block is the screen after them, as `--print` gives it.
`<!-- screen SESSION WIDTHxHEIGHT: KEYS -->` has another size than 100x24.

A check leaves out what another JDK has differently: addresses, and how many steps a run took."""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
PAGE = ROOT / "docs" / "guides" / "debugger-tour.md"
DEBUGGED = ROOT / "tests" / "guests" / "debugged"
#: The programs of the page's sessions, as the page starts them.
SESSIONS = {"till": "shop.Till", "embrace": "Embrace"}
SCREEN = re.compile(r"^<!-- screen (\w+)(?: (\d+)x(\d+))?: (.*?) -->\n```console\n(.*?)^```$", re.M | re.S)
#: Numbers that depend on the JDK: an address, a count of steps.
VARIES = re.compile(r"(?<=@)\d+|\b\d+(?= steps?\b)|(?<=\bstep )\d+|(?<=line )\d+ of \d+")

sys.path.insert(0, str(ROOT / "python"))


def written(page: str) -> str:
    """The page with each screen drawn anew."""
    from determino.client import Client
    from determino.screen import Screen, keys_of, text_of

    screens: dict = {}

    def drawn(found: re.Match) -> str:
        name, width, height, keys = found[1], int(found[2] or 100), int(found[3] or 24), found[4]
        if name not in screens:
            screens[name] = Screen(Client(), mainClass=SESSIONS[name], classPath=str(DEBUGGED / "files"), sourcePaths=[str(DEBUGGED)])
        screen = screens[name]
        for key in keys_of(keys):
            screen.key(key)
            screen.wait(60)
        size = f" {width}x{height}" if found[2] else ""
        return f"<!-- screen {name}{size}: {keys} -->\n```console\n{text_of(screen.draw(width, height))}\n```"

    try:
        return SCREEN.sub(drawn, page)
    finally:
        for screen in screens.values():
            screen.client.close()


def alike(page: str) -> str:
    """A page without what varies from one JDK to another, and without the space that this leaves."""
    return "\n".join(re.sub(r"[ ─]+", " ", VARIES.sub("#", line)).strip() for line in page.splitlines())


def stale(page: str) -> list[str]:
    """The lines of the page that are not as its keys draw them, each with the line as it is drawn."""
    old, new = alike(page).splitlines(), alike(written(page)).splitlines()
    differ = [f"{n}: {a!r} is drawn as {b!r}" for n, (a, b) in enumerate(zip(old, new), 1) if a != b]
    return differ or ([f"{len(old)} lines are drawn as {len(new)}"] if len(old) != len(new) else [])


def main() -> int:
    page = PAGE.read_text(encoding="utf-8")
    if "--check" in sys.argv:
        found = stale(page)
        print("\n".join(found[:20]) or "up to date")
        return 1 if found else 0
    PAGE.write_text(written(page), encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())

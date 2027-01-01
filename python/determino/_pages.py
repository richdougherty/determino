"""The pages of a machine's components, which the terminal's screen and the World view in VS Code both have."""
from __future__ import annotations

from typing import Optional

#: What a page shows of the current machine: headings, and under each a component as `info` gives it.
LOOKS = {
    "THREADS": (("LOCKS", "locks"), ("MACHINES", "machines")),
    "MEMORY": (("PROCESSORS", "processors"), ("PENDING STORES", "stores")),
    "HEAP": (("HEAP", "heap"), ("COLLECTABLE", "gone")),
    "COMPILER": (("COMPILER", "compiler"),),
    "OS": (("OS", "os"),),
    "DISK": (("UNSYNCED WRITES", "writes"), ("FILES", "disk")),
    "NETWORK": (("LINKS AND PACKETS", "links"), ("SOCKETS", "net")),
    "CLASSES": (("CLASSES", "jvm"),),
    "CLOCK": (("CLOCK", "clock"),),
    "CONSOLE": (("CONSOLE", "console"),),
}
#: Lines of a component that begin so are left out: another component of its page has what they say.
ELSEWHERE = {"net": ("cut from ", "travelling: ")}
#: The pages where a line that is not as it was before the last move is marked.
MARKED = ("THREADS", "MEMORY", "HEAP", "OS", "DISK", "NETWORK", "CLOCK")


def sections(page: str, now: list[str], before: Optional[list[Optional[str]]]) -> list[dict]:
    """The headings of a page, each with its lines, and whether a line is not as it was before the last move. `now` and `before` are the
    texts of the page's components."""
    found = []
    for n, (title, component) in enumerate(LOOKS[page]):
        was = set((before[n] or "").splitlines()) if before and page in MARKED else None
        lines = [line for line in now[n].splitlines() if not line.startswith(ELSEWHERE.get(component, ()))]
        found.append({"title": title, "lines": [{"text": line, "changed": was is not None and line not in was} for line in lines]})
    return found

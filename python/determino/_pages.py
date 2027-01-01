"""The pages of a machine's components, which the terminal's screen and the World view in VS Code both have."""
from __future__ import annotations

import collections
from typing import TYPE_CHECKING, Optional

if TYPE_CHECKING:
    from ._world import World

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

#: The pages that are lists to choose from, for a client without lists of its own.
LISTS = ("CHANGES", "FAULTS")

#: The pages about the whole history. Each takes a replay of it.
REPORTS = ("FINDINGS", "TIMELINE", "PROFILE")
#: A page is asked for after each command. In a longer history than this it would hold up the next one for seconds.
MOST_STEPS = 5_000_000
#: So many methods are listed.
METHODS = 40


def report_sections(page: str, world: World, width: int = 80) -> list[dict]:
    """The headings of a page of `REPORTS` with their lines, as `sections` has them."""
    steps = world._native.steps_done()
    if steps > MOST_STEPS:
        commands = {"FINDINGS": "races, leaked-files, lock-order-inversions, missed-notifications and unsynced-outputs", "TIMELINE": "timeline", "PROFILE": "profile"}
        found = [(page, [f"not shown after {steps:,} steps: replaying them takes a while", f"commands: {commands[page]}"])]
    elif page == "FINDINGS":
        found = findings_lines(world.report("findings")["findings"])
    elif page == "TIMELINE":
        found = [(page, str(world.timeline(width)).splitlines())]
    else:
        found = [profile_lines(group) for group in world.report("profile")["groups"]]
    return [{"title": title, "lines": [{"text": line, "changed": False} for line in lines]} for title, lines in found]


def changes_sections(found: dict) -> list[dict]:
    """What the last move changed, as `sections` has it. A line of a value or an object has `origin`: what to ask `worldOrigin` for it."""
    sections_of_it: list[dict] = []
    for row in found["rows"]:
        if row["kind"] == "head" or not sections_of_it:
            sections_of_it.append({"title": row["text"] if row["kind"] == "head" else "CHANGES", "lines": []})
            if row["kind"] == "head":
                continue
        line = {"text": row["text"].strip(), "changed": False}
        if row["kind"] in ("memory", "object"):
            line["origin"] = {**{k: row[k] for k in ("machine", "process", "address")}, "made": row["kind"] == "object"}
        sections_of_it[-1]["lines"].append(line)
    return sections_of_it


def faults_sections(faults: list[dict]) -> list[dict]:
    """The faults that can be done now by the part of the world, as `sections` has them. A line has `words`: the command that does it."""
    parts = {part: [f for f in faults if f["part"] == part] for part in dict.fromkeys(f["part"] for f in faults)}
    return [{"title": part.upper(), "lines": [{"text": f"{f['step']}  {f['about']}".strip(), "changed": False, "words": f"faults {f['step']}"} for f in some]}
            for part, some in parts.items()] or [{"title": "FAULTS", "lines": [{"text": "no fault can be injected now", "changed": False}]}]


def findings_lines(findings: list[dict]) -> list[tuple[str, list[str]]]:
    """A heading for each kind, with the program's own findings below it, and how many there are in the JDK."""
    found: dict[str, list[str]] = {}
    in_jdk = collections.Counter(f["kind"] for f in findings if f["is_jdk"])
    for f in findings:
        lines = found.setdefault(f["kind"], [])
        if f["is_jdk"]:
            continue
        lines.append(f["subject"] + (f"  {f['count']} times" if f["count"] > 1 else ""))
        for a in f["accesses"]:
            what = " ".join(filter(None, (a["operation"], a.get("object"), a.get("value"))))
            lines.append(f"  {a['thread_name']}: {what} at {a['location']}" + ("" if a["step"] is None else f", step {a['step']}"))
    for kind, n in in_jdk.items():
        found[kind].append(f"{n} in the JDK")
    return [(kind.replace("-", " ").upper(), lines) for kind, lines in found.items()] or [("FINDINGS", ["none found in this run"])]


def profile_lines(group: dict) -> tuple[str, list[str]]:
    # The program's own first, and each part by the steps of the method itself.
    title = f"{group['name'] or 'ALL THREADS'}: {group['steps']:,} steps"
    def percent(n: int) -> str:
        return f"{100 * n / max(group['steps'], 1):5.1f}%"
    lines = [f"{percent(m['self'])}  {percent(m['total'])}  {m['method']}" for m in sorted(group["methods"], key=lambda m: m["is_jdk"])[:METHODS]]
    return title, ["  self   total  method", *lines]


def sections(page: str, now: list[str], before: Optional[list[Optional[str]]]) -> list[dict]:
    """The headings of a page, each with its lines, and whether a line is not as it was before the last move. `now` and `before` are the
    texts of the page's components."""
    found = []
    for n, (title, component) in enumerate(LOOKS[page]):
        was = set((before[n] or "").splitlines()) if before and page in MARKED else None
        lines = [line for line in now[n].splitlines() if not line.startswith(ELSEWHERE.get(component, ()))]
        found.append({"title": title, "lines": [{"text": line, "changed": was is not None and line not in was} for line in lines]})
    return found

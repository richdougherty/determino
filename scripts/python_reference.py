#!/usr/bin/env python3
"""Writes docs/reference/python.md from what the Python library says of itself. With --check: is it up to date?"""
import inspect
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "python"))
import determino  # noqa: E402

PAGE = ROOT / "docs" / "reference" / "python.md"
CLASSES = [
    "World",
    "Machine",
    "Process",
    "ScriptedProcess",
    "File",
    "Client",
    "Exchanges",
    "Exchange",
    "Server",
    "Connection",
    "DatagramPeer",
    "Replayed",
    "NativeLibrary",
    "NativeCall",
    "JavaException",
    "DroppedReplies",
    "DroppedReply",
    "Splits",
    "Split",
    "Reply",
    "FailedSyscalls",
    "FailedSyscall",
    "ShortTransfers",
    "ShortTransfer",
    "IoCall",
    "FileSyscall",
    "PowerCuts",
    "PowerCut",
    "Thread",
    "Call",
    "Slot",
    "Object",
    "Array",
    "Ended",
    "Rest",
    "Waits",
    "VirtualThread",
    "MonitorState",
    "NativeBlock",
    "NativeSite",
    "NativeAccessError",
    "HeapUsage",
    "ClockState",
    "SocketState",
    "Sockets",
    "Fault",
    "Traffic",
    "Schedule",
    "LoggedAccess",
    "StaleLoad",
    "Bookmark",
    "NetworkSummary",
    "Flow",
    "Datagram",
    "Accesses",
    "AccessSummary",
    "Conflict",
    "HappensBeforeChain",
    "HappensBeforeStep",
    "Race",
    "LostUpdate",
    "TriedRace",
    "TriedOrder",
    "Hit",
    "DelayedHits",
    "DelayedHit",
    "AlteredHits",
    "AlteredHit",
    "ThrownExceptions",
    "ThrownException",
    "ClockShifts",
    "ClockShift",
    "Access",
    "Profile",
    "Steps",
    "Compiled",
    "Clearable",
    "DeadLocal",
    "Point",
    "FileState",
    "InFlight",
    "Instruction",
    "NativeMemoryError",
]
POINTS = ["begins", "parks", "unparks", "interrupts", "starts", "outputs", "method", "returns", "throws", "reads_socket", "writes_socket", "changes_file", "dead_local", "stack_depth", "allocates_memory", "frees_memory", "uses_memory", "blocks", "line", "instruction", "place", "creates", "text"]
OF_OBJECTS = ["class_name", "address", "fields"]


def signature(name, of):
    words = inspect.signature(of)
    kept = [p.replace(annotation=p.empty) for p in words.parameters.values() if p.name != "self"]
    return f"{name}{words.replace(parameters=kept, return_annotation=words.empty)}"


def said(of):
    """The words, with each `name: what it is` as an item of a list."""
    items = re.compile(r"(?:^|(?<=\. ))([a-z_]+(?: of \w+)?|[a-z_]+(?:, [a-z_]+)+): (?=\S)", re.M)
    text = inspect.getdoc(of) or ""
    names = set(inspect.signature(of).parameters) if inspect.isfunction(of) else set()
    listed = lambda m: "\n- " + ", ".join(f"`{name}`" for name in m[1].split(", ")) + ": "
    text = items.sub(lambda m: listed(m) if set(m[1].split(", ")) <= names else m[0], text)
    text = re.sub(r"\n\n+(?=- `)", "\n", re.sub(r"[ \t]+\n", "\n", text))
    return re.sub(r"(?<!\n)\n(- `)", r"\n\n\1", text, count=1).strip()


def members(of):
    base = {} if of is determino.ScriptedProcess else vars(of.__base__)
    for name, member in {**base, **vars(of)}.items():
        if name.startswith("_"):
            continue
        if isinstance(member, property):
            yield name, member.fget
        elif isinstance(member, staticmethod):
            yield signature(f"{of.__name__}.{name}", member.__func__), member.__func__
        elif inspect.isfunction(member):
            yield signature(name, member), member


def functions(names):
    out = []
    for name in names:
        of = getattr(determino, name)
        out += [f"**`{signature(name, of)}`**", "", said(of), ""]
    return out


def page():
    out = ["# Python API", "", "Written from the library's own words by `scripts/python_reference.py`. "
           "`help(determino)` shows the same. Everything here is in the module `determino`.", ""]
    out += ["[" + c + f"](#{c.lower()})" + (" ·" if c != CLASSES[-1] else "") for c in CLASSES] + [""]
    for c in CLASSES:
        of = getattr(determino, c)
        out += [f"## {c}", ""]
        if of.__doc__:
            out += [said(of), ""]
        # What a process has in common with a machine is said there.
        common = {name for name, _ in members(determino.Machine)} if c == "Process" else set()
        alike = [name for name, member in members(of) if name in common and name not in ("machine", "number")]
        for name, member in members(of):
            if name in alike:
                continue
            out += [f"**`{name}`**", ""] + ([said(member), ""] if member.__doc__ else [])
        if c == "ScriptedProcess":
            out += ["And what any [process](#process) has.", ""]
        if alike:
            out += ["And, of this process, what a [machine](#machine) has: " + ", ".join(f"`{n}`" for n in alike) + ".", ""]
    out += ["## Of an object", "", "What an [object](#object) has beside its fields, which are its attributes.", "", *functions(OF_OBJECTS)]
    out += ["## Points", "", "See [points and steps](points-and-steps.md).", "", *functions(POINTS)]
    out += ["## Other functions", "", *functions(["cached", "debug", "lines", "mysql_packets"])]
    out += ["**`ENDS`**", "", "A thread is gone: `world.run(until={thread: determino.ENDS})`.", "",
            "## Errors", "", f"**`DeterminoError`**: {said(determino.DeterminoError)}", "",
            f"**`NotReached`**: {said(determino.NotReached)}", "",
            "**`NotModelled`**: the program wants something that isn't emulated; the message names it.", "",
            "**`NativeMemoryError`**: the program used [memory outside the heap](../guides/native-memory.md) wrongly; the message says "
            "which thread, where, and where the block was allocated and freed.", "",
            "## Names", "", "**`COMPILE_CHOICES`**, for `Machine.compile`: " + ", ".join(f"`{c}`" for c in determino.COMPILE_CHOICES) + ".", "",
            "**`COMPONENTS`**, for `Machine.look`: " + ", ".join(f"`{c}`" for c in determino.COMPONENTS) + "."]
    return "\n".join(out) + "\n"


if __name__ == "__main__":
    if "--check" in sys.argv:
        sys.exit(None if PAGE.read_text(encoding="utf-8") == page() else f"{PAGE} is out of date: python3 {sys.argv[0]}")
    PAGE.write_bytes(page().encode())

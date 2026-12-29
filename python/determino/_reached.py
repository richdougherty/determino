"""What a program's own classes and a thread's locals lead to in memory, as lines of text: the debugger's page of memory
shows these first, and the JDK's own only when asked."""
from __future__ import annotations

import json
from typing import TYPE_CHECKING, Iterable, Optional

from ._values import Array, Object, address, class_name, fields

if TYPE_CHECKING:
    from ._process import Process
    from ._thread import Thread

#: So many objects are shown with what is in them, and so many elements of each array.
MOST_OBJECTS = 200
MOST_ELEMENTS = 20
#: The packages of the JDK's own classes.
JDK = ("java.", "javax.", "jdk.", "sun.", "com.sun.")


#: Classes whose objects are the JVM's own bookkeeping: their fields say nothing about a program.
OF_THE_JVM = frozenset({"java.lang.Thread", "java.lang.ThreadGroup", "java.lang.Class"})


def is_jdk_class(name: str) -> bool:
    """Whether a class is one of the JDK's own, or one that the JVM makes for a lambda."""
    return name.startswith(JDK) or "$$Lambda" in name


def shown(v: object) -> str:
    """A value as a debugger writes it: an object and an array with their addresses, as `shop.Till@449696`, `int[]@449744`."""
    if isinstance(v, bool) or v is None:
        return {True: "true", False: "false", None: "null"}[v]
    if isinstance(v, str):
        return json.dumps(v, ensure_ascii=False)
    return f"{class_name(v)}@{address(v)}" if isinstance(v, Object) else str(v)


def own_classes(process: Process) -> list[str]:
    """The classes that a JVM has loaded and that are the program's own, by name."""
    return sorted(name for name in process._world._native.class_names(process._id) if not is_jdk_class(name))


def static_lines(process: Process) -> tuple[list[str], list[object]]:
    """A line for each static field of the program's own classes, and the values of those fields."""
    lines, values = [], []
    for name in own_classes(process):
        for field, v in process.static_fields(name).items():
            lines.append(f"{name}.{field} = {shown(v)}")
            values.append(v)
    return lines, values


def local_values(thread: Optional[Thread]) -> list[object]:
    """What the locals of a thread's calls hold, the innermost call first. Only locals with names are known to hold
    objects: a class file has the names if it was compiled with `javac -g`."""
    calls = [] if thread is None or thread.is_gone else thread.calls
    return [v for call in calls if call.class_name and not is_jdk_class(call.class_name) for v in call.values.values()]


def object_lines(roots: Iterable[object]) -> list[str]:
    """The objects that these values lead to: a line for each field, as `shop.Till@449696.balance = 3`, and one for each
    array with its first elements. An object of one of the program's classes is followed through all its fields. An
    object of a JDK class is shown if a local, a static field or a program's object leads to it, and what its own
    fields lead to is not followed, but for arrays. A thread's own object and a class's are named where a field has
    them, and their fields, which are the JVM's bookkeeping, are left out."""
    lines: list[str] = []
    seen: set[int] = set()
    # Each with whether what it leads to is followed.
    queue = [(v, True) for v in roots if isinstance(v, Object)]
    shown_objects = 0
    while queue:
        o, follows = queue.pop(0)
        if address(o) in seen:
            continue
        seen.add(address(o))
        if class_name(o) in OF_THE_JVM:
            continue
        if shown_objects == MOST_OBJECTS:
            lines.append(f"... and more: {MOST_OBJECTS} objects are shown")
            break
        shown_objects += 1
        if isinstance(o, Array):
            some = o[:MOST_ELEMENTS]
            more = f", ... {len(o) - MOST_ELEMENTS} more" if len(o) > MOST_ELEMENTS else ""
            lines.append(f"{shown(o)} = [{', '.join(map(shown, some))}{more}]")
            inside = some if follows else []
        else:
            inside = list(fields(o).values())
            lines += [f"{shown(o)}.{name} = {shown(v)}" for name, v in fields(o).items()] or [f"{shown(o)}: no fields"]
        is_own = not is_jdk_class(class_name(o).removesuffix("[]"))
        for v in inside:
            if isinstance(v, Object) and (follows or isinstance(v, Array)) and "$$Lambda" not in class_name(v):
                queue.append((v, is_own and follows or isinstance(o, Array) and follows))
    return lines


def parts(processes: Iterable[Process], thread: Optional[Thread]) -> list[dict]:
    """The page's parts for these processes of one machine, each with a `heading` and its `text`: the static fields of
    the program's classes, and the objects that those and the thread's locals lead to."""
    statics: list[str] = []
    objects: list[str] = []
    for process in processes:
        if not process._world._native.class_names(process._id):
            continue
        lines, values = static_lines(process)
        mine = thread if thread is not None and thread.who[:2] == process._id else None
        statics += lines
        objects += object_lines([*local_values(mine), *values])
    name = "" if thread is None or thread.is_gone else f" of {thread.name or '/'.join(map(str, thread.who))}"
    return [{"heading": "STATIC FIELDS  of the program's classes", "text": "\n".join(statics) or "none"},
            {"heading": f"OBJECTS  that the locals{name} and the static fields lead to", "text": "\n".join(objects) or "none"}]

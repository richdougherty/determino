"""What an editor shows of a whole world at a glance, as plain data: threads, the memory that they see differently, and
what can happen next."""
from __future__ import annotations

import re
from functools import partial
from typing import TYPE_CHECKING, Any, Callable, Iterable, Optional

from ._expressions import Refused, Scope
from ._values import Call, Object, fields

if TYPE_CHECKING:
    from ._thread import Thread
    from ._views import Views
    from ._world import World

#: The most rows of memory. Those that threads see differently come first.
MOST_PLACES = 60
#: Just after its start a program can have many stores on their way.
MOST_STEPS = 200

#: By the first word of a step: the part of the world that it belongs to, and what it says on a button.
KINDS = {
    "older": ("thread", "Load an older value"), "later": ("thread", "Put off"), "high": ("thread", "High half first"),
    "early": ("thread", "End the wait early"), "shut": ("thread", "Close by half"), "fail": ("thread", "Fail"),
    "drain": ("memory", "Store reaches memory"), "late": ("memory", "Do what was put off"), "reach": ("memory", "Reaches a thread"),
    "arrive": ("network", "Data arrives"), "reset": ("network", "Reset arrives"), "give-up": ("network", "Give up"),
    "deliver": ("network", "Deliver"), "lose": ("network", "Lose"), "twice": ("network", "Deliver twice"),
    "send": ("disk", "Write to disk"), "page": ("disk", "Write page"), "commit": ("disk", "Commit"), "written": ("disk", "Written"),
    "collect": ("process", "Collect garbage"),
}


def picture(world: World, held: Iterable[tuple[int, int, int]], pinned: Iterable[str], text: Callable[[object], str],
            is_ours: Callable[[Call], bool]) -> dict[str, Any]:
    """held: threads that stand still. pinned: places to show whether or not threads differ. text: how a value is written.
    is_ours: whether a call is of the program's own code: only the fields of its objects are shown unasked."""
    threads = world.threads
    held = set(held)
    steps = [step_of(s, world.describe(s)) for s in world.possible_steps() if s[0].isalpha()]
    of_threads: dict[str, list[dict]] = {}
    for s in steps:
        if s["part"] == "thread":
            of_threads.setdefault("/".join(s["step"].split()[1].split("/")[:3]), []).append(s)
    return {
        "threads": [thread_of(t, t.who in held, of_threads.get("/".join(map(str, t.who)), []), is_ours) for t in threads],
        "places": places(world, threads, steps, list(pinned), text, is_ours),
        "steps": [s for s in steps if s["part"] != "thread"][:MOST_STEPS],
        "machines": [{"number": m.number, "status": m.status} for m in world.machines],
    }


def step_of(step: str, said: str) -> dict:
    part, label = KINDS.get(step.split()[0], ("other", step.split()[0].capitalize()))
    return {"step": step, "part": part, "label": label, "about": said.removeprefix(step).strip()}


def thread_of(t: Thread, is_held: bool, ways: list[dict], is_ours: Callable[[Call], bool]) -> dict:
    # Where it stands in the program, even if that is deep in the JDK.
    calls = [c for c in t.calls if c.class_name]
    call = next((c for c in calls if is_ours(c)), calls[0] if calls else None)
    return {
        "step": "/".join(map(str, t.who)), "name": t.name or repr(t), "state": "held" if is_held else "ready" if t.can_go else "waits",
        "next": t.next_step, "at": f"{call.class_name}.{call.method}:{call.line}" if call else "",
        "source": call.source if call else None, "line": call.line if call else None,
        "ways": ways, "errors": t.possible_errors[:3],
    }


def places(world: World, threads: list[Thread], steps: list[dict], pinned: list[str], text: Callable[[object], str],
           is_ours: Callable[[Call], bool]) -> list[dict]:
    found: dict[str, dict] = {}

    def add(name: str, is_pinned: bool, get: Callable[[], Views]) -> None:
        if name in found or len(found) >= 4 * MOST_PLACES:
            return
        try:
            v = get()
        except (Refused, ValueError):
            if is_pinned:
                found[name] = {"name": name, "pinned": True, "memory": None, "volatile": False, "differs": False, "threads": []}
            return
        rows = [{"thread": "/".join(map(str, o.thread.who)), "loads": [text(x) for x in o.may_load],
                 "stores": [None if x is None else text(x) for x in o.pending_stores]} for o in v.threads]
        differs = any(o.pending_stores or o.may_load != [v.in_memory] for o in v.threads)
        found[name] = {"name": name, "pinned": is_pinned, "memory": text(v.in_memory), "volatile": v.is_volatile, "differs": differs,
                       "threads": rows}

    first = threads[0] if threads else None
    for name in pinned:
        if first:
            add(name, True, partial(Scope(first, 0).views, name))
    # What waits to be seen has a name, whether or not a call has the object at hand.
    for s in steps:
        m = re.match(r"([\w.$/\[\]]*@\d+(?:\.[\w$]+|\[\d+\])|[\w.$/]+\.[\w$]+) = ", s["about"]) if s["part"] == "memory" else None
        if m:
            t = next((t for t in threads if s["step"].split()[1].startswith("/".join(map(str, t.who)))), first)
            place = re.sub(r"^[^@]*@", "@", m[1]) if "@" in m[1] else m[1]
            if t:
                add(m[1], False, partial(Scope(t, 0).views, place))
    for t in threads:
        for c in t.calls:
            if not is_ours(c):
                continue
            this = c.values.get("this")
            for name in t.process.static_fields(c.class_name):
                add(f"{c.class_name}.{name}", False, partial(t.process.views, f"{c.class_name}.{name}"))
            if isinstance(this, Object):
                for name in fields(this):
                    add(f"{text(this)}.{name}", False, partial(t.process.views, this, name))
    # Pinned ones stay where they are.
    shown = sorted(found.values(), key=lambda p: (not p["pinned"], not p["differs"]))
    return shown[:max(MOST_PLACES, len(pinned))]

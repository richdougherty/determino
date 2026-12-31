"""Why a run may have reached none of its points, beyond what the machine itself knows (`src/drive/diagnostics.rs`): for `Ended.diagnostics`."""
from __future__ import annotations

import fnmatch
from typing import TYPE_CHECKING, Iterable

from ._points import Point
from ._served import Server

if TYPE_CHECKING:
    from ._world import World

_Who = tuple[int, int, int]


def reasons(world: World, points: list[tuple[list[_Who], Point]], held: Iterable[_Who]) -> list[str]:
    """In words: what of the threads that points are for, of the servers that the script plays, and of the programs."""
    found = []
    held, live = set(held), {t.who for t in world.threads}
    for who in sorted({who for threads, _ in points if not isinstance(threads, str) for who in threads}):
        name = world._native.thread_name(who) or "/".join(map(str, who))
        if who not in live:
            found.append(f"{name} has ended")
        elif who in held:
            found.append(f"{name} was held")
    names = {t.name or "" for t in world.threads}
    for name in sorted({n for n, _ in points if isinstance(n, str)}):
        if not any(fnmatch.fnmatchcase(n, name) for n in names):
            found.append(f"no live thread is named {name}")
    for act in world._attached.values():
        server = getattr(act, "__self__", None)
        if isinstance(server, Server):
            found += [f"the server on port {server.port} {c.pending_reply} on connection {c.number}" for c in server.connections if c.pending_reply]
    for m in world.machines:
        # What ended a thread, or kept the program from starting, stands on the console and nowhere else.
        said = [line.strip() for line in m.console.splitlines() if line.startswith(("Exception in thread ", "Error: "))]
        if said:
            found.append(f"the console of machine {m.number} says: {said[0][:300]}" + (f" (and {len(said) - 1} more)" if said[1:] else ""))
        found += [f"the program on machine {m.number} has exited with status {p.status}" for p in m.processes
                  if p.status is not None and not world._native.is_scripted(p._id)]
    return found

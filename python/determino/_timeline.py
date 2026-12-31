"""When each thread ran, and what state it was in otherwise: `World.timeline`."""
from __future__ import annotations

from typing import TYPE_CHECKING, NamedTuple, Optional

if TYPE_CHECKING:
    from ._thread import Thread
    from ._world import World


class StateSpan(NamedTuple):
    """Consecutive steps of a history in which a thread was in one state.

    start, end: after how many steps it began and ended.
    state: `"RUNNING"` while the thread took steps, otherwise its `Thread.State`: `"RUNNABLE"`, `"BLOCKED"`, `"WAITING"` or
        `"TIMED_WAITING"`."""

    start: int
    end: int
    state: str


class ThreadTimeline(NamedTuple):
    """The states of one thread from its start to its end, in order and without gaps: an entry of `Timeline.threads`."""

    thread: Thread
    name: Optional[str]
    spans: list[StateSpan]


class Timeline:
    """What `World.timeline` returns. `print` it for a chart with one line for each thread.

    threads: a `ThreadTimeline` for each thread that was there during the history, in the order in which they started."""

    def __init__(self, threads: list[ThreadTimeline], text: str) -> None:
        self.threads = threads
        self._text = text

    def __str__(self) -> str:
        return self._text

    def __repr__(self) -> str:
        return f"<timeline of {len(self.threads)} threads>"


def timeline(world: World, width: int) -> Timeline:
    from ._thread import Thread
    lanes, text = world._native.timeline(width)
    return Timeline([ThreadTimeline(Thread(world, who), name, [StateSpan(*s) for s in spans]) for who, name, spans in lanes], text)

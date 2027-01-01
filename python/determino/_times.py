"""Times of day as scripts give them, and what waits for a clock."""
from __future__ import annotations

from datetime import datetime
from typing import TYPE_CHECKING, NamedTuple, Optional, Union

if TYPE_CHECKING:
    from ._machine import Machine
    from ._thread import Thread


def time_text(time: Union[datetime, str]) -> str:
    """A time as RFC 3339 writes it. One without a time zone could be anywhere's."""
    if isinstance(time, str):
        return time
    if time.tzinfo is None:
        raise ValueError(f"{time!r} has no time zone: pass one with `tzinfo`, such as `datetime.timezone.utc`")
    return time.isoformat()


class PendingEvent(NamedTuple):
    """Something that happens once the clock of its machine has come so far: one entry of `World.pending_events`.

    machine: the machine whose clock it waits for.
    seconds: how long until it is due, on that clock.
    kind: "thread" if a wait, a sleep or a delayed call of a thread ends; "data" or "datagram" if data arrives; "reset" if a reset
        or a refusal of a connection arrives; "give-up" if the system stops sending again what gets no answer.
    thread: the thread, for the kind "thread".
    description: what it is, in words."""

    machine: Machine
    seconds: float
    kind: str
    thread: Optional[Thread]
    description: str

    def __str__(self) -> str:
        return f"in {self.seconds:.9g} s, machine {self.machine.number}: {self.kind}, {self.description}"

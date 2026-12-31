"""The virtual threads of a JVM: `Process.virtual_threads`."""
from __future__ import annotations

from typing import TYPE_CHECKING, Optional

from ._thread import Thread
from ._values import Call, Object, address

if TYPE_CHECKING:
    from ._process import Process


class VirtualThread:
    """A virtual thread that was started and has not ended, as it was when it was listed.

    object: its `java.lang.VirtualThread`.
    name: empty if the program gave it none.
    state: RUNNABLE, BLOCKED, WAITING or TIMED_WAITING, as its `getState` returns it.
    on: the monitor that it enters or waits on, or the object that it is parked for, such as `java.lang.Object@4711`, if any.
    carrier: the thread that runs it now, or `None`."""

    def __init__(self, process: Process, object: Object, name: str, state: str, on: Optional[str], carrier: Optional[Thread]):
        self.object, self.name, self.state, self.on, self.carrier = object, name, state, on, carrier
        self._process = process

    @property
    def calls(self) -> list[Call]:
        """The virtual thread's active calls now, innermost first, without those of its carrier. Empty before it first runs."""
        native = self._process._world._native.virtual_thread_calls(self._process._id, address(self.object))
        return [Call(self._process, c, None, n) for n, c in enumerate(native)]

    def __repr__(self) -> str:
        waits = f" for {self.on}" if self.on else ""
        carried = f", carried by {self.carrier.name}" if self.carrier else ""
        return f"<virtual thread {self.name or hex(address(self.object))}: {self.state}{waits}{carried}>"

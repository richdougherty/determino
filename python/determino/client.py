"""The editor side of the Debug Adapter Protocol, for programs and scripts that act as an editor."""
from __future__ import annotations

import io
import queue
import threading
from typing import Any, Optional

from .dap import Adapter, Wire


class _Pipe(io.RawIOBase):
    """What one thread writes another reads."""

    def __init__(self) -> None:
        self._written: queue.Queue[bytes] = queue.Queue()
        self._left = b""

    def readable(self) -> bool:
        return True

    def writable(self) -> bool:
        return True

    def write(self, data: Any) -> int:
        self._written.put(bytes(data))
        return len(data)

    def readinto(self, into: Any) -> int:
        self._left = self._left or self._written.get()
        n = min(len(into), len(self._left))
        into[:n], self._left = self._left[:n], self._left[n:]
        return n


class Refusal(Exception):
    """The adapter refused, and why."""


class Client:
    """A session with an adapter that runs in this process. Events are kept until requested."""

    def __init__(self) -> None:
        there, here = _Pipe(), _Pipe()
        adapter = Adapter(Wire(io.BufferedReader(there), here))
        self._adapter = threading.Thread(target=adapter.run, daemon=True)
        self._adapter.start()
        self._there, self._wire = there, Wire(io.BufferedReader(here), there)
        self._messages: queue.Queue[dict] = queue.Queue()
        threading.Thread(target=self._read, daemon=True).start()
        self._number = 0
        self._events: list[dict] = []

    def _read(self) -> None:
        for message in self._wire:
            self._messages.put(message)

    def request(self, command: str, **arguments: Any) -> dict:
        """What the adapter answers. If it refuses, `Refusal`."""
        self._number += 1
        self._wire.send("request", command=command, arguments=arguments)
        while True:
            m = self._messages.get()
            if m["type"] == "event":
                self._events.append(m)
            elif m["request_seq"] == self._number:
                if not m["success"]:
                    raise Refusal(m.get("message") or command)
                return m.get("body") or {}

    def event(self, wait: Optional[float] = None) -> Optional[tuple[str, dict]]:
        """The next event and what it tells. None if none arrived within the given seconds; without a number, it waits."""
        if self._events:
            m = self._events.pop(0)
        else:
            try:
                m = self._messages.get(timeout=wait)
            except queue.Empty:
                return None
        return m["event"], m.get("body") or {}

    def until(self, name: str) -> dict:
        """Waits for the next event of this name, and passes over the others."""
        while True:
            found = self.event()
            if found and found[0] == name:
                return found[1]

    def close(self) -> None:
        if self._adapter.is_alive():
            self._wire.send("request", command="disconnect", arguments={})
        self._there.write(b"")

"""The editor side of the Debug Adapter Protocol, for programs and scripts that act as an editor."""
from __future__ import annotations

import io
import queue
import socket
import threading
from typing import TYPE_CHECKING, Any, Optional

from .dap import Adapter, Wire

if TYPE_CHECKING:
    from ._world import World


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
    """A session with an adapter: one that runs in this process, or with an address (host, port), one that listens there
    in another process (`python3 -m determino --serve PORT`). Events are kept until requested."""

    def __init__(self, address: Optional[tuple[str, int]] = None, world: Optional[World] = None) -> None:
        """world: a world that a script built, for the adapter in this process to debug in place of one that it launches."""
        self._adapter: Optional[threading.Thread] = None
        self._socket: Optional[socket.socket] = None
        if address is None:
            there, here = _Pipe(), _Pipe()
            adapter = Adapter(Wire(io.BufferedReader(there), here), world=world)
            self._adapter = threading.Thread(target=adapter.run, daemon=True)
            self._adapter.start()
            self._there, self._wire = there, Wire(io.BufferedReader(here), there)
        else:
            self._socket = socket.create_connection(address)
            self._files = self._socket.makefile("rb"), self._socket.makefile("wb")
            self._wire = Wire(*self._files)
        self._messages: queue.Queue[Optional[dict]] = queue.Queue()
        threading.Thread(target=self._read, daemon=True).start()
        self._number = 0
        self._events: list[dict] = []

    def _read(self) -> None:
        try:
            for message in self._wire:
                self._messages.put(message)
        except (OSError, ValueError):
            pass
        # The adapter is gone.
        self._messages.put(None)

    def request(self, command: str, **arguments: Any) -> dict:
        """What the adapter answers. If it refuses, `Refusal`."""
        self._number += 1
        try:
            self._wire.send("request", command=command, arguments=arguments)
        except (OSError, ValueError):
            raise Refusal("the debugger is gone") from None
        while True:
            m = self._messages.get()
            if m is None:
                self._messages.put(None)
                raise Refusal("the debugger is gone")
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
        if m is None:
            self._messages.put(None)
            return "terminated", {}
        return m["event"], m.get("body") or {}

    def until(self, name: str) -> dict:
        """Waits for the next event of this name, and passes over the others."""
        while True:
            found = self.event()
            if found and found[0] == name:
                return found[1]

    def close(self, ends: bool = False) -> None:
        """Leaves the adapter. With `ends`, one in another process ends its program too, and no longer listens."""
        if self._socket is None:
            if self._adapter.is_alive():
                self._wire.send("request", command="disconnect", arguments={})
            self._there.write(b"")
            return
        if self._socket.fileno() < 0:
            return
        for leave in (lambda: self._wire.send("request", command="disconnect", arguments={"terminateDebuggee": ends}),
                      self._files[1].close, lambda: self._socket.shutdown(socket.SHUT_RDWR), self._files[0].close):
            try:
                leave()
            except (OSError, ValueError):
                pass
        self._socket.close()

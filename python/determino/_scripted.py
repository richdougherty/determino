"""Processes that a script drives instead of a program."""

from __future__ import annotations

import errno
import os
from typing import TYPE_CHECKING, Any, Callable, Iterable, List, Optional, Tuple, Union

from ._errors import NotReached
from ._process import Process

if TYPE_CHECKING:
    from ._machine import Machine
    from ._split import Splits
    from ._world import World


class ScriptedProcess(Process):
    """A scripted process without a program: the script drives it one kernel call at a time (`Machine.scripted_process`). Files, locks,
    and the network treat it like any other process; only what it does next comes from the script.

    Kernel errors raise Python's `OSError` (such as `FileNotFoundError`), and the process continues. If a call would have
    to wait, it is `NotReached` and nothing happens. With `now=False`, the process stands before the call instead, completes
    it when it can while the world runs, and `answer` holds the result."""

    def open(self, path: str, mode: str = "r", *, now: bool = True) -> File:
        """Opens a file.

        mode: r, w, a, or x, optionally with +, as in Python's `open`. Always in bytes."""
        return self._call(now, "open", path, mode)

    def file(self, number: int) -> File:
        """The file that it has open by this number. 0 is standard input, 1 is standard output, and 2 is standard error: the
        console, or whatever the parent process chose."""
        return File(self, number)

    def list(self, path: str, *, now: bool = True) -> List[str]:
        return self._call(now, "list", path)

    def make_directory(self, path: str, *, now: bool = True) -> None:
        self._call(now, "make directory", path)

    def remove(self, path: str, *, now: bool = True) -> None:
        self._call(now, "remove", path)

    def remove_directory(self, path: str, *, now: bool = True) -> None:
        self._call(now, "remove directory", path)

    def rename(self, path: str, to: str, *, now: bool = True) -> None:
        """Renames a file, replacing whatever was at the new name."""
        self._call(now, "rename", path, to)

    def attributes(self, path: str, *, now: bool = True) -> List[str]:
        """The names of a file's extended attributes (`listxattr`). What Java's `UserDefinedFileAttributeView` calls `note` is
        `user.note` here."""
        return self._call(now, "attributes", path)

    def get_attribute(self, path: str, name: str, *, now: bool = True) -> bytes:
        return self._call(now, "get attribute", path, name)

    def set_attribute(self, path: str, name: str, value: bytes, *, now: bool = True) -> None:
        """Sets an extended attribute of a file (`setxattr`). On Linux the name begins with `user.`; those that begin with `trusted.`
        or `security.` are for root."""
        self._call(now, "set attribute", path, name, value.decode("latin-1"))

    def remove_attribute(self, path: str, name: str, *, now: bool = True) -> None:
        self._call(now, "remove attribute", path, name)

    def memory_file(self, *, now: bool = True) -> File:
        """Creates a file without a name (Linux's `memfd_create`), open for reading and writing. It is gone when the last process that
        has it open closes it."""
        return self._call(now, "memory file")

    def umask(self, mask: int, *, now: bool = True) -> int:
        """Sets the permission bits that new files and directories of this process will lack, such as `0o077`, and returns the
        previous ones. The default is `0o022`. A process that it starts inherits them."""
        return self._call(now, "umask", mask)

    def connect(self, port: int, to: Optional[Machine] = None, *, now: bool = True) -> File:
        """Connects to a listener on this machine or another machine. Its connection request must arrive as a network step, so
        this is mostly used with `now=False`."""
        socket = self._call(True, "socket")
        address = self._world._native.address(to.number) if to else ""
        try:
            return self._call(now, "connect", socket.number, address, port)
        except (NotReached, OSError):
            socket.close()
            raise

    def listen(self, port: int) -> File:
        """Listens for incoming connections on this port; `accept` returns them."""
        socket = self._call(True, "socket")
        try:
            self._call(True, "bind", socket.number, port)
            self._call(True, "listen", socket.number)
        except OSError:
            socket.close()
            raise
        return socket

    def datagram_socket(self, port: int = 0) -> File:
        """A socket for datagrams (UDP) on this port, or on any free one. `File.send_to` and `File.receive_from` use it, and a
        `watcher` tells when a datagram has arrived. `determino.DatagramPeer` does all that for a script."""
        socket = self._call(True, "datagram socket")
        try:
            self._call(True, "bind", socket.number, port)
        except OSError:
            socket.close()
            raise
        return socket

    def watcher(self) -> File:
        """Something that tells which of the files it watches have something to read: a connection to accept on a
        listener, bytes on a connection, or the other end's close. `watcher.watch(file)` adds a file."""
        return self._call(True, "watcher")

    def wait_on(self, watcher: Optional[File], *, seconds: Optional[float] = None) -> None:
        """Between its calls, the process waits from now on for what this watcher has to tell; with None, no more.
        When a file that the watcher watches has something, the process wakes as a step of its own in a run, before
        any time goes by, and the run calls what `World.attach` gave for the process.

        seconds: the process wakes at the latest when this much time has gone by on its machine's monotonic clock, with no files in
            `woken`. This ends one wait: later ones have no limit until `wait_on` gives one again."""
        self._world._native.waits_on(self._id, watcher.number if watcher else None, None if seconds is None else round(seconds * 1e9))

    def woken(self) -> Optional[List[File]]:
        """The files that woke the process from its wait, once: the process then waits again. None if nothing woke it."""
        woken = self._world._native.woken(self._id)
        return None if woken is None else [File(self, number) for number, _ in woken]

    def print(self, words: str) -> None:
        """Writes to the console."""
        self.file(1).write(words)

    def exit(self, status: int = 0, *, now: bool = True) -> None:
        self._call(now, "exit", status)

    def answer(self) -> Any:
        """The result of its last call: the return value of the method that began it, or its error. If still in
        progress, `NotReached`."""
        answer = self._world._native.answer(self._id)
        if answer is None:
            raise NotReached(f"{self} has not returned yet; next step is {self.main.next_step}")
        return self._result(*answer)

    def _call(self, now: bool, call: str, *arguments: object) -> Any:
        """Makes a kernel call and returns its result, or with `now` false only stands before it."""
        words = [str(a).lower() if isinstance(a, bool) else str(a) for a in arguments]
        if not now:
            self._world._native.leave(self._id, call, words)
            return None
        answer = self._world._native.act(self._id, call, words)
        if answer is None:
            raise NotReached(f"{self} would block on {call}; pass now=False to allow blocking")
        return self._result(*answer)

    # Within this class `list` is the method above.
    def _result(self, kind: str, words: List[str]) -> Any:
        if kind == "error":
            number = getattr(errno, words[0], 0)
            raise OSError(number, os.strerror(number) if number else words[0])
        if kind == "nothing":
            return None
        if kind == "names":
            return words
        if kind == "number":
            return int(words[0])
        if kind == "truth":
            return words[0] == "true"
        if kind == "open":
            return File(self, int(words[0]))
        if kind == "datagram":
            return words[2].encode("latin-1"), (words[0], int(words[1]))
        if kind == "bytes":
            return words[0].encode("latin-1")
        raise AssertionError(f"the native module answered with {kind!r}")

    def __repr__(self) -> str:
        return f"<scripted process {self._step_id}>"


class File:
    """An open file or connection held by a scripted process. Each call behaves like those of `ScriptedProcess`."""

    def __init__(self, process: ScriptedProcess, number: int):
        self._process, self.number = process, number

    def read(self, count: int = 1 << 20, at: Optional[int] = None, *, now: bool = True) -> bytes:
        """Reads at most the given number of bytes from the current position or a given offset. Returns no bytes at end of file."""
        return self._call(now, "read", count, "" if at is None else at)

    def write(self, data: Union[bytes, str], at: Optional[int] = None, *, now: bool = True) -> int:
        """Writes bytes or UTF-8 text and returns the number of bytes written."""
        data = data.encode() if isinstance(data, str) else bytes(data)
        return self._call(now, "write", data.decode("latin-1"), "" if at is None else at)

    def seek(self, to: int, *, now: bool = True) -> int:
        return self._call(now, "seek", to)

    def size(self, *, now: bool = True) -> int:
        return self._call(now, "size")

    def truncate(self, size: int, *, now: bool = True) -> None:
        self._call(now, "resize", size)

    def sync(self, contents_only: bool = False, *, now: bool = True) -> None:
        """Flushes buffered data until durable: `fsync` or `fdatasync`."""
        self._call(now, "sync", contents_only)

    def lock(self, start: int = 0, count: int = (1 << 63) - 1, *, shared: bool = False, wait: bool = True,
             now: bool = True) -> bool:
        """Locks the byte range for the process, matching Java's `FileLock`. If another process holds the lock, `wait=False`
        returns False."""
        return self._call(now, "lock", start, count, shared, wait)

    def unlock(self, start: int = 0, count: int = (1 << 63) - 1, *, now: bool = True) -> None:
        self._call(now, "unlock", start, count)

    def watch(self, file: File) -> None:
        """This file, a watcher (`ScriptedProcess.watcher`), tells from now on when `file` has something to read."""
        self._call(True, "watch", file.number)

    def unwatch(self, file: File) -> None:
        self._call(True, "unwatch", file.number)

    def accept(self, *, now: bool = True) -> File:
        """Accepts the next incoming connection on a listening port."""
        return self._call(now, "accept")

    def send_to(self, data: Union[bytes, str], address: Tuple[str, int]) -> int:
        """Sends a datagram to an address, such as `(machine.address, 5353)`. It arrives by a network step."""
        data = data.encode() if isinstance(data, str) else bytes(data)
        return self._call(True, "send to", address[0], address[1], data.decode("latin-1"))

    def receive_from(self, count: int = 65535, *, peek: bool = False, wait: bool = True,
                     now: bool = True) -> Tuple[bytes, Tuple[str, int]]:
        """Receives the next datagram: its data, and the sender's address as `(address, port)`. A datagram longer than `count` is
        cut off, as in a real system.

        peek: the datagram stays there for the next call (`MSG_PEEK`).
        wait: with False, `BlockingIOError` if there is none (`MSG_DONTWAIT`)."""
        return self._call(now, "receive from", count, peek, not wait)

    def receive(self, count: int = 1 << 20, *, peek: bool = False, wait: bool = True, now: bool = True) -> bytes:
        """Receives at most the given number of bytes from a connection, like `read`. Returns no bytes once the other end has
        closed it.

        peek: the bytes stay there for the next call (`MSG_PEEK`).
        wait: with False, `BlockingIOError` if nothing has arrived (`MSG_DONTWAIT`)."""
        return self._call(now, "receive from", count, peek, not wait)

    def on(self, world: World) -> File:
        """This file in a copy of its world (`World.copy`)."""
        return File(ScriptedProcess(world, *self._process._id), self.number)

    def each_split(self, data: Union[bytes, str], outcome: Callable[[World], object], *, cuts: int = 1,
                   at: Optional[Iterable[int]] = None, truncate: bool = False) -> Splits:
        """Shows whether the program depends on how data is divided into TCP segments. Runs `outcome` with the data written in one piece,
        then once for each place to cut it, where the program reads the first part before the rest is written, and once
        with every byte by itself:

            print(socket.each_split(b"PING\\r\\n", lambda world: (world.run(), world.machines[0].console)[1]))

        Each run starts from a copy of the world as it is now, and the world itself does not move.

        outcome: runs a world and returns what a user would notice, which is compared with `==`. An exception counts as an outcome.
            `socket.on(world)` is this connection in that world, to read a reply from.
        cuts: with 2, also each pair of places, and so on. The number of runs grows accordingly.
        at: only these offsets, in bytes.
        truncate: closes the connection after the first part instead of writing the rest."""
        from ._split import each_split
        return each_split(self._process._world, lambda world, part: self.on(world).write(part), lambda world: self.on(world).close(),
                          data, outcome, cuts, at, truncate)

    def shutdown_output(self, *, now: bool = True) -> None:
        """Closes the write half of the connection; data sent by the other end can still be read."""
        self._call(now, "says all")

    def close(self, *, now: bool = True) -> None:
        self._call(now, "close")

    def _call(self, now: bool, call: str, *arguments: object) -> Any:
        return self._process._call(now, call, self.number, *arguments)

    def __eq__(self, other: object) -> bool:
        return isinstance(other, File) and (self._process, self.number) == (other._process, other.number)

    def __hash__(self) -> int:
        return hash(self.number)

    def __repr__(self) -> str:
        return f"<open {self.number} of {self._process!r}>"

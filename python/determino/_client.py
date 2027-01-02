"""A client of a server under test, which the script plays (`World.connect_client`)."""

from __future__ import annotations

from typing import TYPE_CHECKING, Callable, Optional, Union

from ._errors import NotReached
from ._exchanges import Exchange, Exchanges, Messages, each_exchange
from ._scripted import File, ScriptedProcess

if TYPE_CHECKING:
    from ._machine import Machine
    from ._world import Ended, World

#: What is more than the buffers hold is sent in pieces of so many bytes.
_PIECE = 16_384


class Client:
    """A connection to a server in the world, with the script as the client (`World.connect_client`).

    world: the world of the server.
    socket: the connection as a `File` of a scripted process, for all that `request` doesn't do: `write` a part of a request,
        `each_split`, `shutdown_output`, `close`.
    ended: how the server ended the connection, as far as the client has read: "closed", "reset", or None if it is still open."""

    def __init__(self, world: World, socket: File, ended: Optional[str] = None):
        self.world, self.socket, self.ended = world, socket, ended

    def request(self, data: Union[bytes, str] = b"", *, seconds: float = 0, max_steps: Optional[int] = 1_000_000_000) -> bytes:
        """Sends the data, runs the world until nothing more can happen, and returns all bytes that have arrived. Without data it only
        returns what the server sends by itself, such as a greeting.

        Time stands still meanwhile, so that no timeout of the server expires while the script waits for the reply.

        data: bytes, or text as UTF-8.
        seconds: then lets time advance by at most this much, for a server that replies after a delay, or to see a timeout.
        max_steps: the limit for each run of the world. `NotReached` if the server is still busy then, or doesn't read the data."""
        rest = data.encode() if isinstance(data, str) else bytes(data)
        parts = []
        while True:
            sent = self._write(rest) if rest else 0
            rest = rest[sent:]
            self._ran(self.world.run(hold=["time"], max_steps=max_steps))
            part = self._read()
            parts.append(part)
            if self.ended or not rest and not part:
                break
            if not sent and not part:
                raise NotReached(f"the server does not read: {len(rest)} bytes could not be sent")
        if seconds and not self.ended:
            self._ran(self.world.run(seconds=seconds, max_steps=max_steps))
            parts.append(self._read())
            if parts[-1] and not self.ended:
                parts.append(self.request(max_steps=max_steps))
        return b"".join(parts)

    def on(self, world: World) -> Client:
        """This connection in a copy of its world (`World.copy`), to try several requests from the same moment."""
        return Client(world, self.socket.on(world), self.ended)

    def each_exchange(self, messages: Union[Messages, Callable[[Optional[Exchange]], Messages]], depth: int = 1, *,
                      most: int = 1000, seconds: float = 0, max_steps: Optional[int] = 1_000_000_000) -> Exchanges:
        """Sends each of the messages from this moment, each in its own copy of the world, and lists the replies. With a greater
        depth, each message is sent again after each of these, and so on: all sequences of up to `depth` messages. What does the
        server allow before a login, or after half of one?

            tree = client.each_exchange({"login": b"PASS 1234\\r\\n", "wrong": b"PASS 0\\r\\n", "read": b"GET\\r\\n"}, depth=2)
            print(tree)
            print(tree["wrong", "read"].reply)

        The server isn't started again and no message is sent twice, so a thousand exchanges with a small server take seconds. A
        sequence stops where the server ends the connection. This client stays where it is.

        messages: by name, what to send: bytes, text, or a function that is given the `Client` there and returns them. Or a list
            of bytes, which are then their own names. Or a function that is given the last `Exchange`, None at first, and returns
            one of these: for a message that repeats something from the reply, such as a token.
        most: ValueError if there are more exchanges. 10 messages with a depth of 3 are 1110.
        seconds, max_steps: as for `request`, for each message."""
        return each_exchange(self, messages, depth, most, {"seconds": seconds, "max_steps": max_steps})

    def _write(self, data: bytes) -> int:
        """How much of it the connection took: all of it in one piece, or, if that doesn't fit, as many pieces as do."""
        sent = 0
        for size in (len(data), _PIECE):
            while sent < len(data):
                try:
                    sent += self.socket.write(data[sent:sent + size])
                except NotReached:
                    break
        return sent

    def _read(self) -> bytes:
        """What has arrived, without waiting."""
        parts = []
        while not self.ended:
            try:
                parts.append(self.socket.read())
            except NotReached:
                break
            except ConnectionResetError:
                self.ended = "reset"
            else:
                if not parts[-1]:
                    self.ended = "closed"
        return b"".join(parts)

    @staticmethod
    def _ran(ended: Ended) -> None:
        if ended.reason == "limit":
            raise NotReached(f"the server is still busy: {ended}")

    def __repr__(self) -> str:
        return f"<client {self.socket!r}{', ' + self.ended if self.ended else ''}>"


def connect_client(world: World, port: int, machine: Optional[Machine], name: str) -> Client:
    if machine is None:
        machines = world.machines
        if len(machines) != 1:
            raise ValueError(f"the world has {len(machines)} machines; pass machine=, the one with the server")
        machine = machines[0]
    process: ScriptedProcess = machine.scripted_process(name)
    process.connect(port, now=False)
    world.run(hold=["time"], max_steps=1_000_000_000)
    try:
        return Client(world, process.answer())
    except ConnectionRefusedError as e:
        raise ConnectionRefusedError(e.errno, f"{e.strerror}: {_who_listens(world, machine, port)}") from None


def _who_listens(world: World, machine: Machine, port: int) -> str:
    """Why nobody took the connection: the ports that are open, and each program that has ended, with the last line it printed."""
    ports = sorted({int(s.local.rpartition(":")[2]) for s in world.sockets() if s.machine == machine.number and s.state == "listening"})
    if port in ports:
        return f"the server opened port {port} only after this; run the world until it listens, and then connect"
    found = [f"nothing listens on port {port} of this machine; open: {', '.join(map(str, ports)) or 'none'}"]
    ended = [p.status for p in machine.processes if p.status is not None]
    if ended:
        printed = machine.console.strip().splitlines()
        found.append(f"a program has ended with status {ended[-1]}" + (f"; the console's last line: {printed[-1]}" if printed else ""))
    return "; ".join(found)

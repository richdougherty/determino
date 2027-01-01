"""A server that the script plays.

The program under test connects to a port on another machine of the world. No program runs there: a scripted process
accepts the connections and reads what arrives, and hands it to Python code, which replies when and how the script
likes. So the server's state is the script's own, each reply can be held back, split or reordered, and everything
that went over each connection is on record.

    world = determino.World()
    server = determino.Server(world, 6379)       # a machine "server" with a listener
    jvm = world.java(..., arguments=[server.machine.address, "6379"])
    server.on_data = lambda connection, data: connection.send(b"+OK\\r\\n")
    world.run()

The server's process waits, as a real server does, until its listener or one of its connections has something. It
wakes as a step of its own in a run, before any time goes by, and the run then calls `serve` (`World.attach`). A
script can also call `serve()` itself at any moment, between two runs that hold threads.
"""
from __future__ import annotations

from typing import TYPE_CHECKING, Callable, Iterable, Optional, Union

from ._dropped import DroppedReplies, Reply, Watch, each_dropped_reply
from ._errors import NotReached
from ._suggestions import SuggestsNames

if TYPE_CHECKING:
    from ._machine import Machine
    from ._scripted import File
    from ._split import Splits
    from ._world import World


class Connection(SuggestsNames):
    """One connection that a `Server` has accepted. `server.connections` lists them in the order they were accepted."""

    def __init__(self, server: Server, file: File, number: int):
        self.server, self.file, self.number = server, file, number
        #: What arrived and no handler has taken yet.
        self.unread = b""
        #: Everything that went over the connection, in order: ("in" or "out", bytes).
        self.log: list[tuple[str, bytes]] = []
        #: Answers that wait for `release`.
        self.held: list[bytes] = []
        #: Replies on their way out, each with its time on the server's monotonic clock in nanoseconds: see `send`.
        self._delayed: list[tuple[int, bytes]] = []
        #: While true, `send` keeps replies back in `held`.
        self.holding = False
        self.open = True
        #: Nothing that is sent from now on arrives: a reply was dropped (`Server.each_dropped_reply`).
        self._is_silent = False

    def send(self, data: Union[bytes, str], *, delay: float = 0) -> None:
        """Sends now, or keeps it back while `holding` is true. A closed connection raises `ConnectionError`.

        delay: sends after this many seconds on the server's monotonic clock, as a server that takes that long to answer. Meanwhile it is
            one of `World.pending_events`, and the server does whatever else comes. It is not sent if the connection is closed by then."""
        data = data.encode() if isinstance(data, str) else bytes(data)
        if delay < 0:
            raise ValueError(f"delay={delay}: a reply cannot be sent in the past")
        if delay:
            self._delayed.append((self.server._now() + round(delay * 1e9), data))
            self.server._wait()
        elif self.holding:
            self.held.append(data)
        else:
            self._write(data)

    def release(self, count: Optional[int] = None) -> None:
        """Sends the first `count` replies that were kept back (all of them without a count)."""
        count = len(self.held) if count is None else count
        for data in self.held[:count]:
            self._write(data)
        del self.held[:count]

    def close(self) -> None:
        """Closes the server's end. The program reads the end of the stream."""
        if self.open:
            self.file.close()
            self.open = False

    def each_split(self, data: Union[bytes, str], outcome: Callable[[World], object], *, cuts: int = 1,
                   at: Optional[Iterable[int]] = None, truncate: bool = False) -> Splits:
        """Shows whether the program depends on how data is divided into TCP segments. Runs `outcome` with the data written in one piece,
        then once for each place to cut it, where the program reads the first part before the rest is written, and once
        with every byte by itself:

            print(connection.each_split(b"PING\\r\\n", lambda world: (world.run(), world.machines[0].console)[1]))

        Each run starts from a copy of the world as it is now, and the world itself does not move.

        outcome: runs a world and returns what a user would notice, which is compared with `==`. An exception counts as an outcome.
            `connection.server.on(world)` is the server of that world.
        cuts: with 2, also each pair of places, and so on. The number of runs grows accordingly.
        at: only these offsets, in bytes.
        truncate: closes the connection after the first part instead of writing the rest."""
        from ._split import each_split

        def there(world: World) -> Connection:
            return self.server.on(world).connections[self.number]
        return each_split(self.server.world, lambda world, part: there(world).send(part), lambda world: there(world).close(),
                          data, outcome, cuts, at, truncate)

    @property
    def pending_reply(self) -> str:
        """What the program may be waiting for on this connection, in words: replies that are kept back, or none to what it said last. Empty
        if the server spoke last, or the connection is closed."""
        if not self.open:
            return ""
        if self.held:
            return f"holds {len(self.held)} repl{'ies' if self.held[1:] else 'y'} until `release`"
        if self.log and self.log[-1][0] == "in":
            said = self.log[-1][1]
            return f"has not replied to {said[:60]!r}{'...' if said[60:] else ''}"
        return ""

    def _write(self, data: bytes) -> None:
        if self.server._watch and self.server._watch.drops(self, data):
            self._is_silent = True
            if self.server._watch.close:
                self.close()
        if self._is_silent:
            return
        if not self.open:
            raise ConnectionError(f"cannot send {len(data)} bytes: connection {self.number} is closed")
        self.log.append(("out", data))
        self.file.write(data)

    def __repr__(self) -> str:
        return f"<connection {self.number}>"


class Server(SuggestsNames):
    """A server that the script plays, listening on `port` of a machine of its own (or of `machine`).

    Set the handlers to say what it does: `on_connect(connection)`, `on_data(connection, data)` and
    `on_close(connection)`. A handler replies with `connection.send(...)`, at once or later; `connection.holding = True`
    keeps replies back until `connection.release()`. `machine.address` is what the program connects to."""

    def __init__(self, world: World, port: int, *, machine: Optional[Machine] = None, name: str = "server"):
        self.world, self.port = world, port
        self.machine = machine or world.machine(name)
        self.process = self.machine.scripted_process(name)
        self.listener = self.process.listen(port)
        self.watcher = self.process.watcher()
        self.watcher.watch(self.listener)
        self.process.wait_on(self.watcher)
        self.connections: list[Connection] = []
        self.on_connect: Callable[[Connection], object] = lambda connection: None
        self.on_data: Callable[[Connection, bytes], object] = lambda connection, data: None
        self.on_close: Callable[[Connection], object] = lambda connection: None
        #: Notes each reply, and drops one, during `each_dropped_reply`.
        self._watch: Optional[Watch] = None
        world.attach(self.process, self.serve, self.on)

    def on(self, world: World) -> Server:
        """The server of a copy of its world (`World.copy`): the copy's own from the moment of the copy, with the same
        connections, what they have said so far, and the handlers' state (a shallow copy of each attribute, a copy of
        each list and dict). The original stays with its world."""
        import copy
        from ._scripted import File, ScriptedProcess
        # A copy of the world has it already.
        there = getattr(world._attached.get(self.process._id), "__self__", None)
        if isinstance(there, Server):
            return there
        other = copy.copy(self)
        other.world = world
        other.machine = world.machines[self.machine.number]
        other.process = ScriptedProcess(world, self.process._id[0], self.process._id[1])
        other.listener = File(other.process, self.listener.number)
        other.watcher = File(other.process, self.watcher.number)
        for name, value in vars(self).items():
            if isinstance(value, (list, dict, set)) and name != "connections":
                setattr(other, name, copy.copy(value))
        other.connections = []
        twins = {}
        for c in self.connections:
            twin = copy.copy(c)
            twin.server, twin.file = other, File(other.process, c.file.number)
            twin.log, twin.held, twin._delayed = list(c.log), list(c.held), list(c._delayed)
            twins[id(c)] = twin
            other.connections.append(twin)
        # Handlers' own books that point at connections (who tracks a key, who is subscribed) point at the twins.
        def moved(value: object) -> object:
            if id(value) in twins:
                return twins[id(value)]
            if isinstance(value, list):
                return [moved(v) for v in value]
            if isinstance(value, dict):
                return {k: moved(v) for k, v in value.items()}
            return value
        for name, value in vars(other).items():
            if name not in ("connections", "world", "machine", "process", "listener", "watcher"):
                setattr(other, name, moved(value))
        for name in ("on_connect", "on_data", "on_close"):
            handler = getattr(self, name)
            if getattr(handler, "__self__", None) is self:
                setattr(other, name, getattr(other, handler.__name__))
        other._watch = self._watch and self._watch.copy()
        world.attach(other.process, other.serve, other.on)
        return other

    def serve(self) -> bool:
        """Accepts what waits to be accepted, reads what has arrived, and tells the handlers. Whether there was anything."""
        busy = self._send_due()
        # What woke the process is taken: it waits again for the next.
        self.process.woken()
        while True:
            try:
                file = self.listener.accept()
            except NotReached:
                break
            self.watcher.watch(file)
            connection = Connection(self, file, len(self.connections))
            self.connections.append(connection)
            self.on_connect(connection)
            busy = True
        for connection in list(self.connections):
            while connection.open:
                try:
                    data = connection.file.read()
                except (NotReached, OSError):
                    break
                busy = True
                if not data:
                    connection.close()
                    self.on_close(connection)
                    break
                connection.log.append(("in", data))
                connection.unread += data
                self.on_data(connection, data)
        self._wait()
        return busy

    def _send_due(self) -> bool:
        """Sends the delayed replies whose time has come, the earliest first. Whether there were any."""
        now = self._now()
        due = sorted((at, c.number, n) for c in self.connections for n, (at, _) in enumerate(c._delayed) if at <= now)
        for _, number, n in due:
            connection = self.connections[number]
            if connection.open:
                # By then a script may hold replies back.
                connection.send(connection._delayed[n][1])
        for connection in self.connections:
            connection._delayed = [(at, data) for at, data in connection._delayed if at > now]
        return bool(due)

    def _wait(self) -> None:
        """Waits for the program, and at most until the next delayed reply is due."""
        ends = [at for c in self.connections if c.open for at, _ in c._delayed]
        left = max(min(ends) - self._now(), 0) if ends else None
        self.world._native.waits_on(self.process._id, self.watcher.number, left)

    def _now(self) -> int:
        return self.world._native.clock(self.machine.number)[3]

    def each_dropped_reply(self, outcome: Callable[[World], object], *, close: bool = False,
                           only: Optional[Callable[[Reply], object]] = None) -> DroppedReplies:
        """Shows what the program does when the server has carried out a request but its reply is lost. Runs the world once with every reply
        delivered, then once more for each reply of that run, with only that reply dropped:

            print(server.each_dropped_reply(lambda world: (world.run(), server.on(world).paid)[1]))

        There is one run per reply, always the same ones: nothing is random. Each run starts from a copy of the world as it is now, and the
        world itself does not move.

        outcome: runs a world and returns what a user would notice, which is compared with `==`. In a run with a dropped reply, an exception such as a
            failed assertion counts as an outcome. It must use the world that it is given: `server.on(world)` is that world's server.
        close: the server closes the connection instead of replying. Otherwise the connection stays open and nothing more
            arrives on it, so a program without a timeout waits forever.
        only: chooses the replies to drop: `only=lambda reply: b"PAY" in reply.request`."""
        return each_dropped_reply(self, outcome, close, only)

    def transcript(self) -> str:
        """What went over each connection, for a person to read."""
        lines = []
        for connection in self.connections:
            for way, data in connection.log:
                lines.append(f"{connection.number} {'<-' if way == 'in' else '->'} {data!r}")
        return "\n".join(lines)


class DatagramPeer:
    """A scripted UDP peer on `port` of a machine of its own (or of `machine`).

    Set `on_datagram(data, sender)` to handle each datagram. It replies with `peer.send(data, sender)`, at once or
    later, as often as it likes. `World.inject_datagram` sends with another sender address."""

    def __init__(self, world: World, port: int, *, machine: Optional[Machine] = None, name: str = "peer"):
        self.world, self.port = world, port
        self.machine = machine or world.machine(name)
        self.process = self.machine.scripted_process(name)
        self.socket = self.process.datagram_socket(port)
        self.watcher = self.process.watcher()
        self.watcher.watch(self.socket)
        self.process.wait_on(self.watcher)
        #: Every datagram that arrived or was sent, in order: ("in" or "out", data, the other's address).
        self.log: list[tuple[str, bytes, tuple[str, int]]] = []
        self.on_datagram: Callable[[bytes, tuple[str, int]], object] = lambda data, sender: None
        world.attach(self.process, self.serve, self.on)

    @property
    def address(self) -> tuple[str, int]:
        """Where others send to."""
        return self.machine.address, self.port

    def send(self, data: Union[bytes, str], to: tuple[str, int]) -> None:
        data = data.encode() if isinstance(data, str) else bytes(data)
        self.log.append(("out", data, to))
        self.socket.send_to(data, to)

    def serve(self) -> bool:
        """Receives the datagrams that have arrived and passes each to `on_datagram`. Returns whether there were any."""
        self.process.woken()
        busy = False
        while True:
            try:
                data, sender = self.socket.receive_from()
            except NotReached:
                return busy
            except ConnectionRefusedError:
                # Port unreachable: an earlier send found no receiver.
                continue
            busy = True
            self.log.append(("in", data, sender))
            self.on_datagram(data, sender)

    def on(self, world: World) -> DatagramPeer:
        """The peer of a copy of its world (`World.copy`), with what it has seen so far. A handler that is a method of a class of
        yours made from `DatagramPeer` is the copy's own; any other function is shared by both."""
        import copy
        from ._scripted import File, ScriptedProcess
        there = getattr(world._attached.get(self.process._id), "__self__", None)
        if isinstance(there, DatagramPeer):
            return there
        other = copy.copy(self)
        other.world, other.machine = world, world.machines[self.machine.number]
        other.process = ScriptedProcess(world, *self.process._id)
        other.socket, other.watcher = (File(other.process, f.number) for f in (self.socket, self.watcher))
        for name, value in vars(self).items():
            if isinstance(value, (list, dict, set)):
                setattr(other, name, copy.copy(value))
        if getattr(self.on_datagram, "__self__", None) is self:
            other.on_datagram = getattr(other, self.on_datagram.__name__)
        world.attach(other.process, other.serve, other.on)
        return other

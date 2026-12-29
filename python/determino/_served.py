"""A server that the script plays.

The program under test connects to a port on another machine of the world. No program runs there: a scripted process
accepts the connections and reads what arrives, and hands it to Python code, which answers when and how the script
likes. So the server's state is the script's own, each answer can be held back, split or reordered, and everything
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

from typing import TYPE_CHECKING, Callable, Optional, Union

from ._errors import NotReached

if TYPE_CHECKING:
    from ._machine import Machine
    from ._scripted import File
    from ._world import World


class Connection:
    """One connection that a `Server` has accepted. `server.connections` lists them in the order they were accepted."""

    def __init__(self, server: Server, file: File, number: int):
        self.server, self.file, self.number = server, file, number
        #: What arrived and no handler has taken yet.
        self.unread = b""
        #: Everything that went over the connection, in order: ("in" or "out", bytes).
        self.log: list[tuple[str, bytes]] = []
        #: Answers that wait for `release`.
        self.held: list[bytes] = []
        #: While true, `send` keeps answers back in `held`.
        self.holding = False
        self.open = True

    def send(self, data: Union[bytes, str]) -> None:
        """Sends now, or keeps it back while `holding` is true."""
        data = data.encode() if isinstance(data, str) else bytes(data)
        if self.holding:
            self.held.append(data)
        else:
            self._write(data)

    def release(self, count: Optional[int] = None) -> None:
        """Sends the first `count` answers that were kept back (all of them without a count)."""
        count = len(self.held) if count is None else count
        for data in self.held[:count]:
            self._write(data)
        del self.held[:count]

    def close(self) -> None:
        """Closes the server's end. The program reads the end of the stream."""
        if self.open:
            self.file.close()
            self.open = False

    def _write(self, data: bytes) -> None:
        self.log.append(("out", data))
        self.file.write(data)

    def __repr__(self) -> str:
        return f"<connection {self.number}>"


class Server:
    """A server that the script plays, listening on `port` of a machine of its own (or of `machine`).

    Set the handlers to say what it does: `on_connect(connection)`, `on_data(connection, data)` and
    `on_close(connection)`. A handler answers with `connection.send(...)`, at once or later; `connection.holding = True`
    keeps answers back until `connection.release()`. `machine.address` is what the program connects to."""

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
            twin.log, twin.held = list(c.log), list(c.held)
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
        world.attach(other.process, other.serve, other.on)
        return other

    def serve(self) -> bool:
        """Accepts what waits to be accepted, reads what has arrived, and tells the handlers. Whether there was anything."""
        busy = False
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
        return busy

    def transcript(self) -> str:
        """What went over each connection, for a person to read."""
        lines = []
        for connection in self.connections:
            for way, data in connection.log:
                lines.append(f"{connection.number} {'<-' if way == 'in' else '->'} {data!r}")
        return "\n".join(lines)

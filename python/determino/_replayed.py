"""A script-played server that says again what a real server said.

`record` is a proxy on real sockets between a real client and a real server; it writes down what each said, in order.
`Replayed` plays the server's part of such a recording in a world. The client's requests are counted, not compared,
since they differ from run to run (process ids, names, times); what the server said after the client's n-th message
is said after the n-th again. A function for the protocol tells where one message ends: `mysql_packets` for MySQL
and MariaDB, `lines` for protocols of lines.

    python3 -m determino.record 3399 3306 session.json      # then run the real client against port 3399

    database = determino.Replayed(world, 3306, "session.json")
    database.hold_from = 3               # from the fourth exchange on, the script releases each message itself
    ...
    database.connections[0].release(1)
"""
from __future__ import annotations

import json
import os
from typing import TYPE_CHECKING, Callable, Optional, Union

from ._served import Connection, Server

if TYPE_CHECKING:
    from ._world import World

#: Splits bytes into the whole messages at their start, and the rest.
Messages = Callable[[bytes], tuple[list[bytes], bytes]]


def mysql_packets(data: bytes) -> tuple[list[bytes], bytes]:
    """The MySQL or MariaDB packets at the start of `data` (3 bytes of length, 1 of sequence, the payload), and the rest."""
    packets = []
    while len(data) >= 4 and len(data) >= 4 + int.from_bytes(data[:3], "little"):
        size = 4 + int.from_bytes(data[:3], "little")
        packets.append(data[:size])
        data = data[size:]
    return packets, data


def lines(data: bytes) -> tuple[list[bytes], bytes]:
    """The complete lines at the start of `data`, each with its line end, and the rest."""
    *whole, rest = data.split(b"\n")
    return [line + b"\n" for line in whole], rest


class Replayed(Server):
    """A `Server` that says again what a real server said, from a recording made with `python3 -m determino.record`
    (a file's name, or its content). `messages` tells where one message of the protocol ends: `mysql_packets` or `lines`.
    `connection` chooses which of the recorded connections is played.

    `exchanges`: for each, how many messages the client sends first and the messages the server answers with. A
    recording that begins with the server speaking has a first exchange of no client messages.

    `hold_from`: from this exchange on the answers are not sent but held, message by message, in the connection's
    `held`, for the script to send with `connection.release(count)`."""

    def __init__(self, world: World, port: int, recording: Union[str, list], messages: Messages = mysql_packets, *,
                 connection: int = 0, **more: object):
        super().__init__(world, port, **more)
        self.messages = messages
        if isinstance(recording, str):
            with open(recording, encoding="utf-8") as f:
                recording = json.load(f)
        self.exchanges: list[tuple[int, list[bytes]]] = []
        #: For each exchange, what the client had sent before it when the recording was made.
        self.asked: list[bytes] = []
        asked, said = b"", b""
        for way, data in [*recording[connection], ["c", ""]]:
            data = bytes.fromhex(data)
            if way == "c" and said:
                self.exchanges.append((len(messages(asked)[0]), messages(said)[0]))
                self.asked.append(asked)
                asked, said = b"", b""
            if way == "c":
                asked += data
            else:
                said += data
        self.hold_from: Optional[int] = None
        #: For each connection's number: [the exchange it is at, the client's messages seen in it].
        self.at: dict[int, list[int]] = {}
        self.on_connect = self._connected
        self.on_data = self._heard

    def exchange_containing(self, words: Union[bytes, str]) -> int:
        """The number of the first exchange in which the recorded client sent these words (bytes or a string), for
        `hold_from`: `database.hold_from = database.exchange_containing("SELECT 1")`."""
        words = words.encode() if isinstance(words, str) else words
        return next(number for number, asked in enumerate(self.asked) if words in asked)

    @property
    def keep_back_from(self) -> Optional[int]:
        """The name of `hold_from` before 0.109."""
        return self.hold_from

    @keep_back_from.setter
    def keep_back_from(self, exchange: Optional[int]) -> None:
        self.hold_from = exchange

    def _connected(self, connection: Connection) -> None:
        self.at[connection.number] = [0, 0]
        self._say(connection)

    def _heard(self, connection: Connection, data: bytes) -> None:
        requests, connection.unread = self.messages(connection.unread)
        self.at[connection.number][1] += len(requests)
        self._say(connection)

    def _say(self, connection: Connection) -> None:
        at = self.at[connection.number]
        while at[0] < len(self.exchanges) and at[1] >= self.exchanges[at[0]][0]:
            answers = self.exchanges[at[0]][1]
            if self.hold_from is not None and at[0] >= self.hold_from:
                connection.held.extend(answers)
            else:
                connection.send(b"".join(answers))
            at[1] -= self.exchanges[at[0]][0]
            at[0] += 1


def record(listen: int, target: int, path: str, host: str = "127.0.0.1") -> None:
    """Passes each connection made to port `listen` on to port `target`, one connection after another, and writes to
    `path` after each: a list of connections, each a list of ["c" or "s", hex] in the order the chunks passed. Runs
    until stopped."""
    import select
    import socket
    listener = socket.create_server((host, listen))
    connections = []
    while True:
        client = listener.accept()[0]
        server = socket.create_connection((host, target))
        chunks = []
        connections.append(chunks)
        open_ = True
        while open_:
            for side in select.select([client, server], [], [])[0]:
                data = side.recv(65536)
                if not data:
                    open_ = False
                    break
                chunks.append(["c" if side is client else "s", data.hex()])
                (server if side is client else client).sendall(data)
        client.close()
        server.close()
        # Under its name there is always a whole recording: the one before, or this one.
        beside = f"{path}.part"
        with open(beside, "w", encoding="utf-8") as f:
            json.dump(connections, f)
        os.replace(beside, path)

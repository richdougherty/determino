"""Every sequence of some messages to a server, from one moment: `Client.each_exchange`."""

from __future__ import annotations

import re
from typing import TYPE_CHECKING, Callable, Iterable, Iterator, Mapping, NamedTuple, Optional, Union

from ._errors import NotReached

if TYPE_CHECKING:
    from ._client import Client

Message = Union[bytes, str, "Callable[[Client], bytes]"]
Messages = Union[Mapping[str, Message], Iterable[Union[bytes, str]]]


class Exchange(NamedTuple):
    """A message to the server, and what came back.

    path: the names of the messages sent on this connection, this one last.
    reply: the bytes that came back.
    ended: how the server ended the connection: "closed", "reset", or None if it is still open.
    unreached: why the server did not come to rest, in words, or None."""

    path: tuple[str, ...]
    reply: bytes
    ended: Optional[str]
    unreached: Optional[str] = None

    def __str__(self) -> str:
        shown = f"not reached: {self.unreached}" if self.unreached else repr(self.reply) + (f" {self.ended}" if self.ended else "")
        return f"{'  ' * (len(self.path) - 1)}{self.path[-1]}: {shown}"


class Exchanges:
    """The results of `Client.each_exchange`, as a tree.

    all: an `Exchange` for each message sent. What followed it comes right after it.

    `print` shows each message with its reply, indented under the one before it."""

    def __init__(self, client: Client, messages: Callable[[Optional[Exchange]], Mapping[str, Message]], all: list[Exchange],
                 options: dict):
        self._client, self._messages, self.all, self._options = client, messages, all, options

    def __iter__(self) -> Iterator[Exchange]:
        return iter(self.all)

    def __len__(self) -> int:
        return len(self.all)

    def __getitem__(self, path: Union[str, tuple[str, ...]]) -> Exchange:
        """The exchange at the end of this path, such as `tree["login", "read"]`."""
        path = (path,) if isinstance(path, str) else tuple(path)
        for exchange in self.all:
            if exchange.path == path:
                return exchange
        raise KeyError(path)

    def extra_replies(self, reply: bytes, expected: Mapping[str, int] = {}) -> list[Exchange]:
        """The exchanges in which one message got more replies than one: the server read a part of the message as messages of their
        own, such as the data of a command that it refused, or the rest of a request's body. Whoever writes those data then gives the
        server commands.

            tree.extra_replies(rb"HTTP/1.1 [2-5]")        # HTTP
            tree.extra_replies(rb"^\\d{3} ", {"two": 2})     # SMTP, FTP

        reply: a regular expression that occurs once in each reply. `^` matches at each line,
            but a reply can also follow another without a line end, as after an HTTP body.
        expected: how many replies are right, for messages that hold several."""
        return [e for e in self.all if len(re.findall(reply, e.reply, re.M)) > expected.get(e.path[-1], 1)]

    def client_after(self, *path: str) -> Client:
        """The connection after these messages, in a copy of the world, to go on from there. They are sent again: the tree keeps no
        worlds, which would take megabytes each."""
        client = self._client.on(self._client.world.copy())
        for n in range(1, len(path) + 1):
            last = self[path[:n - 1]] if n > 1 else None
            _send(client, self._messages(last)[path[n - 1]], self._options)
        return client

    def __str__(self) -> str:
        return "\n".join(map(str, self.all))

    def __repr__(self) -> str:
        return f"<{len(self.all)} exchanges>"


def each_exchange(client: Client, messages: Union[Messages, Callable[[Optional[Exchange]], Messages]], depth: int, most: int,
                  options: dict) -> Exchanges:
    if depth < 1:
        raise ValueError("depth must be at least 1")
    given = messages if callable(messages) else lambda last: messages

    def named(last: Optional[Exchange]) -> Mapping[str, Message]:
        found = given(last)
        return found if isinstance(found, Mapping) else {_name(m): m for m in found}

    found: list[Exchange] = []

    def follow(here: Client, last: Optional[Exchange]) -> None:
        path = last.path if last else ()
        for name, message in named(last).items():
            if len(found) == most:
                raise ValueError(f"more than {most} exchanges: pass fewer messages, less depth, or a greater `most`")
            copy = here.on(here.world.copy())
            unreached, reply = None, b""
            try:
                reply = _send(copy, message, options)
            except NotReached as e:
                unreached = str(e)
            found.append(Exchange((*path, name), reply, copy.ended, unreached))
            if len(path) + 1 < depth and not copy.ended and not unreached:
                follow(copy, found[-1])

    follow(client, None)
    return Exchanges(client, named, found, options)


def _name(message: Union[bytes, str]) -> str:
    return repr(message if isinstance(message, str) else message.decode("latin-1"))[1:-1]


def _send(client: Client, message: Message, options: dict) -> bytes:
    return client.request(message(client) if callable(message) else message, **options)

"""One run for each reply of a played server, in which that one reply is dropped: `Server.each_dropped_reply`."""
from __future__ import annotations

from typing import TYPE_CHECKING, Callable, NamedTuple, Optional

from ._errors import NotModelled

if TYPE_CHECKING:
    from ._served import Connection, Server
    from ._world import World


class Reply(NamedTuple):
    """One reply of a played server: the data of one `connection.send`.

    number: its place among the replies of the run, from 1.
    connection: the number of the connection.
    request: what the program sent last on this connection before the reply.
    data: the reply itself."""

    number: int
    connection: int
    request: bytes
    data: bytes

    def __str__(self) -> str:
        return f"reply {self.number}, {_short(self.data)} to {_short(self.request)} on connection {self.connection}"


class DroppedReply(NamedTuple):
    """A run in which one reply was dropped, and its outcome."""

    reply: Reply
    outcome: object


class DroppedReplies:
    """The results of `Server.each_dropped_reply`.

    baseline: the outcome with every reply delivered.
    replies: the replies of that run, in order.
    runs: a `DroppedReply` for each reply that was dropped, each in a run of its own.
    different: those of `runs` whose outcome differs from the baseline.

    `print` shows the baseline, the number of runs, and each run that differs."""

    def __init__(self, baseline: object, replies: list[Reply], runs: list[DroppedReply]):
        self.baseline, self.replies, self.runs = baseline, replies, runs

    @property
    def different(self) -> list[DroppedReply]:
        return [r for r in self.runs if r.outcome != self.baseline]

    def __str__(self) -> str:
        different = self.different
        head = f"dropped {len(self.runs)} of {len(self.replies)} replies, one per run; {len(different)} differ{'s' * (len(different) == 1)} from the baseline {self.baseline!r}"
        return "\n".join([head, *(f"without {r.reply}: {r.outcome!r}" for r in different)])

    def __repr__(self) -> str:
        return f"<{len(self.runs)} dropped replies, {len(self.different)} differ>"


class Watch:
    """The replies that a server gives, and which one is dropped."""

    def __init__(self, dropped: Optional[Reply] = None, close: bool = False):
        self.replies: list[Reply] = []
        self.dropped, self.close = dropped, close

    def copy(self) -> Watch:
        """For the server of a copy of the world, which goes on counting for itself."""
        other = Watch(self.dropped, self.close)
        other.replies = list(self.replies)
        return other

    def drops(self, connection: Connection, data: bytes) -> bool:
        """Notes a reply that is about to be sent. Whether it is the one to drop."""
        request = next((said for way, said in reversed(connection.log) if way == "in"), b"")
        reply = Reply(len(self.replies) + 1, connection.number, request, data)
        self.replies.append(reply)
        return self.dropped is not None and reply.number == self.dropped.number


def each_dropped_reply(server: Server, outcome: Callable[[World], object], close: bool,
                       only: Optional[Callable[[Reply], object]]) -> DroppedReplies:
    def run(watch: Watch) -> object:
        world = server.world.copy()
        server.on(world)._watch = watch
        return outcome(world)

    baseline = Watch()
    seen = run(baseline)
    runs = []
    for reply in baseline.replies:
        if only is not None and not only(reply):
            continue
        watch = Watch(reply, close)
        try:
            came: object = run(watch)
        except NotModelled:
            raise
        except Exception as e:
            came = f"{type(e).__name__}: {e}"
        # Up to the dropped reply nothing differs, unless `outcome` depends on more than its world.
        if watch.replies[:reply.number] != baseline.replies[:reply.number]:
            raise ValueError(f"the run that drops {reply} differs from the baseline before that reply: `outcome` must depend only on the world "
                             "it is given, and handlers must keep their state on the server")
        runs.append(DroppedReply(reply, came))
    return DroppedReplies(seen, baseline.replies, runs)


def _short(data: bytes) -> str:
    return repr(data[:60]) + ("..." if data[60:] else "")

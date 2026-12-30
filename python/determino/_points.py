"""Places where a run can stop, and the words that name them."""

from __future__ import annotations

import re
from typing import TYPE_CHECKING, Any, Optional, Union

if TYPE_CHECKING:
    from ._values import Call


class Point:
    """A place where a thread stops before doing what is there."""

    def __init__(self, *words: object):
        self.words = [str(w) for w in words]

    def __repr__(self) -> str:
        return f"{self.words[0]}({', '.join(map(repr, self.words[1:]))})"

    def __eq__(self, other: object) -> bool:
        return isinstance(other, Point) and self.words == other.words

    def __hash__(self) -> int:
        return hash(tuple(self.words))


def method(name: str, called_from: str = "") -> Point:
    """The first instruction of `Class.method`, or `Class.method(I)V` with a descriptor when there are overloads. If it has no
    code, as in an interface, the first instruction of whatever implements it: `method("java.sql.Connection.commit")` is the
    `commit` of every driver and of every proxy.

    called_from: only when the method that called it is this one, as in `method("Connection.commit", called_from="Pool.close")`.

    Classes can be named with or without their package."""
    return Point("method", name, "from", called_from) if called_from else Point("method", name)


def returns(name: str) -> Point:
    """A return from `Class.method`, before the method's call ends. The value that it returns is the last of
    `thread.calls[0].operands`. A call that ends with an exception does not return."""
    return Point("returns", name)


def reads_socket(port: Optional[int] = None) -> Point:
    """A read from a TCP connection, before the thread reads; with a port, only from a connection that has this port at
    either end."""
    return Point("socket", "read", "" if port is None else port)


def writes_socket(port: Optional[int] = None) -> Point:
    """A write to a TCP connection, before the thread writes; with a port, only to a connection that has this port at
    either end."""
    return Point("socket", "write", "" if port is None else port)


def throws(name: str = "") -> Point:
    """A `throw` of an exception of this class or of a subclass, before it is thrown; without a name, of any exception.
    The exception is the last of `thread.calls[0].operands`."""
    return Point("throws", name) if name else Point("throws")


def line(where: str, number: int) -> Point:
    """The first instruction of a source line, in `Class` or `Class.method`."""
    return Point("line", where, number)


def instruction(where: str, at: int) -> Point:
    """The instruction of `Class.method` at byte offset `at`, as numbered by `javap -c` and `Call.bytecode`."""
    return Point("instruction", where, at)


def place(name: str, kind: str = "") -> Point:
    """A step on `Class.field` of any object, on an array element such as `int[]`, or on `Class` itself as a lock. The kind:
    load, store, swap, lock, try lock, unlock, wait, notify, or any other kind shown by `Thread.next_step`. Without one: any."""
    return Point("place", name, kind)


def text(words: str) -> Point:
    """A step whose description, as returned by `Thread.next_step`, contains these words."""
    return Point("text", words)


def creates(name: str) -> Point:
    """The allocation of an object of this class, or of an array such as `creates("Node[]")`. `Thread.fail` can make it fail."""
    return Point("new", name)


def begins(name: str = "") -> Point:
    """The very beginning of a thread with this name, or of any thread."""
    return Point("begins", name)


def says(words: str) -> Point:
    """A machine has just written these words to its console during this run. For one machine, use `machine.says(words)`."""
    return Point("says", "", words)


#: A thread is gone: `world.run(until={thread: ENDS}, hold=...)`; of any thread, one that ends on this run.
ENDS = Point("ends")


def next_line_point(calls: list[Call], into: bool) -> Point:
    """The next source line of the innermost call, or of a call that it makes."""
    return Point("into" if into else "next", len(calls), calls[0].line or 0)


_LINE = re.compile(r"([\w.$/<>]+):(\d+)")
_INSTRUCTION = re.compile(r"([\w.$/<>]+(?:\(.*)?)@(\d+)")
_KINDS = ("load", "store", "swap", "lock", "try lock", "unlock", "wait", "woken", "again", "try again", "notify")


def as_point(p: Union[Point, str]) -> Point:
    """`Class.method`, `Class.method:12`, `Class:12`, `Class.method@16`, a step: `store Class.field`, `new Class`,
    `begins NAME`, `ends` or `says WORDS`; `returns Class.method`, `throws` or `throws Class`, `Class.method from
    Class.caller`; `reads socket` or `writes socket`, and a port after it for the connections of that port."""
    if isinstance(p, Point):
        return p
    if p == "ends":
        return ENDS
    if p == "begins" or p.startswith("begins "):
        return begins(p[7:])
    if p.startswith("says "):
        return says(p[5:])
    if m := _LINE.fullmatch(p):
        return line(m[1], int(m[2]))
    if m := _INSTRUCTION.fullmatch(p):
        return instruction(m[1], int(m[2]))
    if p.startswith("new "):
        return creates(p[4:])
    if m := re.fullmatch(r"(read|write)(s?) socket(?: :?(\d+))?", p):
        if not m[2]:
            raise ValueError(f"{p!r}: expected `{m[1]}s socket`, with a port after it or none")
        return Point("socket", m[1], m[3] or "")
    if p.startswith("returns "):
        return returns(p[8:].strip())
    if p == "throws" or p.startswith("throws "):
        return throws(p[7:].strip())
    if " from " in p and all("." in part and " " not in part.strip() for part in p.split(" from ")) and p.count(" from ") == 1:
        called, caller = p.split(" from ")
        return method(called.strip(), called_from=caller.strip())
    for kind in sorted(_KINDS, key=len, reverse=True):
        if p.startswith(kind + " "):
            return place(p[len(kind) + 1:], kind)
    if m := re.fullmatch(r"(enter|call|invoke|method) (\S+)", p):
        raise ValueError(f"{p!r}: a method's name alone, {m[2]!r}, is the point where a thread enters it")
    if " " in p or "." not in p:
        raise ValueError(f"{p!r} is not a method, line, or step; see determino.method, line, place, text")
    return method(p)


def typed(p: Point) -> str:
    """A point as `as_point` reads it, where it can be written so: `store Till.balance`, `Till.pay:6`, `new Node`."""
    kind, *words = p.words
    if kind == "place":
        return f"{words[1]} {words[0]}".strip()
    if kind in ("line", "source"):
        return f"{words[0]}:{words[1]}"
    if kind == "instruction":
        return f"{words[0]}@{words[1]}"
    if kind == "socket":
        return f"{words[0]}s socket {words[1]}".strip()
    return " ".join(w for w in ([] if kind == "method" else [kind]) + words if w)


def as_points(until: Any) -> list[Point]:
    """None, a point, or several."""
    if until is None:
        return []
    if isinstance(until, (Point, str)):
        return [as_point(until)]
    return [as_point(p) for p in until]


def points_by_thread(until: Any) -> list[tuple[list[tuple[int, int, int]], Point]]:
    """Each point after the threads that it is for. An empty list of threads means all of them."""
    if isinstance(until, dict):
        return [([t.who], p) for t, points in until.items() for p in as_points(points)]
    return [([], p) for p in as_points(until)]

"""What somebody types in a debugger to see a value or to set one: a local, a static field or an address, and what it leads to."""
from __future__ import annotations

import re

from ._thread import Thread
from ._values import Array, Call, Object
from ._views import Views

#: `@ADDRESS`, `#SLOT`, `[INDEX]` or a name.
PART = r"@\d+|#\d+|\[\d+\]|[\w$<>]+"
#: What can follow the first part.
STEP = r"\[\d+\]|[\w$<>]+"
#: A place alone. Everything else is a Java expression.
PLACE = rf"({PART})(\.({STEP})|\[\d+\])*"
#: A value as written in Java.
LITERAL = r'"[^"]*"|\'[^\']\'|-?\d+(\.\d*(e-?\d+)?)?'


class Refused(Exception):
    """What was asked for is not there, or makes no sense."""


class Scope:
    """One call of a thread: the names in an expression are looked up from there."""

    def __init__(self, thread: Thread, index: int = 0):
        self.thread, self.index = thread, index
        self.process = thread.process

    @property
    def call(self) -> Call:
        calls = self.thread.calls
        if self.index >= len(calls):
            raise Refused("thread has no such stack frame")
        return calls[self.index]

    def evaluate(self, text: str) -> object:
        """A value as written in Java, or that of a place."""
        if text in ("true", "false", "null"):
            return {"true": True, "false": False, "null": None}[text]
        if re.fullmatch(r"-?\d+", text):
            return int(text)
        if re.fullmatch(r"-?\d+\.\d*(e-?\d+)?", text):
            return float(text)
        if re.fullmatch(r'"[^"]*"|\'[^\']\'', text):
            return text[1:-1]
        return self.read(text)

    def evaluate_to_keep(self, text: str) -> object:
        """The same, to be stored somewhere: an object that the expression has made is only in a copy of the world."""
        found = self.evaluate(text)
        if isinstance(found, Object) and found._process._world is not self.process._world:
            raise Refused(f"{text} allocates an object, which cannot be stored here")
        return found

    def read(self, place: str) -> object:
        """The value of a local, a static field or an address, or of what it leads to; or of any other Java expression."""
        if not place:
            raise Refused("missing expression to print")
        if not re.fullmatch(PLACE, place):
            try:
                return self.thread.evaluate(place, call=self.index)
            except ValueError as e:
                raise Refused(str(e)) from None
        parts = re.findall(PART, place)
        first, rest = parts[0], parts[1:]
        found: object
        if first.startswith("@"):
            found = self.process.object_at(int(first[1:]))
        elif first.startswith("#"):
            slot = self.call.locals[int(first[1:])]
            found = self.process.object_at(slot) if rest else slot
        elif self.thread.calls and first in self.call.raw_locals:
            found = self.call.raw_locals[first]
            if rest or self.object_in(found) is not None:
                found = self.call.local(first)
        elif first == "this" and self.thread.calls:
            found = self.call.local(0)
        else:
            found, rest = self._static_field(place, parts)
        return follow(found, joined(rest))

    def _static_field(self, place: str, parts: list[str]) -> tuple[object, list[str]]:
        """The value of the static field that the parts begin with, and the parts after it. The class may have a package."""
        for n in range(2, len(parts) + 1):
            try:
                return self.process.static_field(".".join(parts[:n])), parts[n:]
            except ValueError:
                continue
        raise Refused(f"no local variable or static field named {place}")

    def object_in(self, value: int) -> object:
        """A class file doesn't say which locals are references. If an object begins at this address, it may be one."""
        try:
            return self.process.object_at(value) if value > 0 else None
        except ValueError:
            return None

    def assign(self, place: str, value: object) -> None:
        """Gives a local, a field or an element another value."""
        *before, last = re.findall(PART, place) or [""]
        if not before and self.thread.calls and last in self.call.raw_locals:
            return self.call.change(last, value)
        try:
            self.process.views(place)
        except ValueError:
            owner = self.read(joined(before)) if before else None
            if not isinstance(owner, Object):
                raise Refused(f"{place} is not a local variable, field, or element") from None
            return self.process.change(owner, last.strip("[]"), value)
        self.process.change(place, value)

    def address(self, place: str) -> int:
        """Where a static field, a field of an object or an element of an array is in memory."""
        *before, last = re.findall(PART, place) or [""]
        if not before and self.thread.calls and last in self.call.raw_locals:
            raise Refused(f"{place} is a local variable and can only be modified by its own thread")
        try:
            return self.process.address_of(place)
        except ValueError:
            try:
                owner = self.read(joined(before)) if before else None
            except Refused:
                owner = None
            if not isinstance(owner, Object):
                raise Refused(f"{place} is not a field or element") from None
            try:
                return self.process.address_of(owner, last.strip("[]"))
            except ValueError:
                raise Refused(f"{owner!r} has no field or element {last}") from None

    def views(self, place: str) -> Views:
        """A field or an element as each thread has it."""
        try:
            return self.process.views(place)
        except ValueError:
            *before, last = re.findall(PART, place) or [""]
            try:
                owner = self.read(joined(before)) if before else None
            except Refused:
                owner = None
            if not isinstance(owner, Object):
                raise Refused(f"{place} is not a field or element") from None
            return self.process.views(owner, last.strip("[]"))


def joined(parts: list[str]) -> str:
    return ".".join(parts).replace(".[", "[")


def follow(found: object, path: str) -> object:
    """What `.field[3].other` of a value is."""
    for part in re.findall(STEP, path):
        if part.startswith("["):
            if not isinstance(found, Array):
                raise Refused(f"{found!r} is not an array")
            n = int(part[1:-1])
            if n >= len(found):
                raise Refused(f"index {n} out of bounds for array of length {len(found)}")
            found = found[n]
        elif isinstance(found, Array):
            if part != "length":
                raise Refused(f"{found!r} has no field {part}")
            found = len(found)
        elif not isinstance(found, Object):
            raise Refused(f"{found!r} has no field {part}")
        else:
            try:
                found = found[part]
            except KeyError:
                raise Refused(f"{found!r} has no field {part}") from None
    return found

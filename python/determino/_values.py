"""What a thread's calls and a process's memory hold: numbers, strings, objects, and arrays."""

from __future__ import annotations

from typing import TYPE_CHECKING, Any, Iterator, NamedTuple, Union

if TYPE_CHECKING:
    from ._process import Process


class Slot(NamedTuple):
    """What an active call has in one of its slots, as a variable with this descriptor: `Slot(1, "Ljava/lang/String;")`. For
    `Thread.evaluate` in methods whose class files don't name their variables."""

    number: int
    descriptor: str


def to_native(value: object) -> tuple[str, object]:
    """The kind of a value and the value, as the native module takes them."""
    if value is None:
        return "reference", 0
    if isinstance(value, Object):
        return "reference", value._address
    # A bool is an int, too, so it is first.
    for kind, python_type in (("truth", bool), ("whole", int), ("float", float), ("text", str)):
        if isinstance(value, python_type):
            return kind, value
    raise TypeError(f"not a Java value: {value!r}")


class Call:
    """One active call of a thread."""

    def __init__(self, process: Process, native: tuple, thread: Optional[tuple[int, int, int]], depth: int):
        self._process, self._thread, self._depth = process, thread, depth
        frame, self._names, self._values, self.loader, self.source = native
        (self.class_name, self.method, self.descriptor, self.line, self.bytecode, self.instruction, self.locals,
         self.operands) = frame

    @property
    def names_and_slots(self) -> list[tuple[str, int]]:
        return self._names

    @property
    def raw_locals(self) -> dict[str, int]:
        """Local variables by name, where the class file includes them (javac -g). In a method without them, such as the JDK's own,
        `this` and the parameters `arg0`, `arg1` and so on, with what is in their slots now. References are numbers here:
        `thread.process.object_at(number)` returns the referenced object."""
        return {name: self.locals[slot] for name, slot in self._names}

    @property
    def values(self) -> dict[str, object]:
        """Local variables by name, with each value resolved to an object, a string, a number, or a boolean."""
        return {name: self._process._from_native(v) for (name, _), v in zip(self._names, self._values)}

    def change(self, name: str, value: object) -> None:
        """Sets a local variable to another value: a number, a boolean, a string, an object, or None. No step of the program
        performs this change."""
        if self._thread is None:
            raise ValueError("cannot change a local variable of a virtual thread's call; use the calls of its carrier")
        self._process._world._native.change_local(self._thread, self._depth, name, *to_native(value))

    def local(self, local: Union[int, str]) -> object:
        """The object a local variable refers to, by its slot number or name. In an instance method, local 0 is `this`."""
        return self._process.object_at(self.raw_locals[local] if isinstance(local, str) else self.locals[local])

    def __repr__(self) -> str:
        # What the JVM does without a class file has only a name.
        name = f"{self.class_name}.{self.method}" if self.class_name else self.method
        return f"{name}:{self.line}" if self.line else name


class Object:
    """An object as memory currently holds it. Access its fields as attributes, or `object["name"]` when a name conflicts
    with Python's."""

    def __init__(self, process: Process, address: int):
        self._process, self._address = process, address
        self._read()

    def _read(self, start: int = 0, end: int = 0) -> tuple[str, str, Any, int]:
        """The kind of thing at the address now ("object", "array", or "class"), its class, its contents, and an array's length.
        An array's contents are its elements from `start` up to `end`."""
        found = self._process._world._native.thing(self._process._id, self._address, start, end)
        if found is None:
            raise ValueError(f"no object at {self._address}")
        return found

    @property
    def _class_name(self) -> str:
        return self._read()[1]

    def _fields(self) -> dict[str, Any]:
        kind, _, contents, _ = self._read()
        return {name: self._process._from_native(v) for name, v in contents} if kind == "object" else {}

    def __getitem__(self, name: str) -> Any:
        return self._fields()[name]

    def __getattr__(self, name: str) -> Any:
        if name.startswith("__"):
            raise AttributeError(name)
        try:
            return self._fields()[name]
        except KeyError:
            raise AttributeError(f"{self._class_name} has no field {name}") from None

    def __dir__(self) -> list[str]:
        return list(self._fields())

    def __eq__(self, other: object) -> bool:
        return isinstance(other, Object) and (self._address, self._process) == (other._address, other._process)

    def __hash__(self) -> int:
        return hash(self._address)

    def __repr__(self) -> str:
        return f"<{self._class_name}@{self._address}>"


class Array(Object):
    def __len__(self) -> int:
        return self._read()[3]

    def __getitem__(self, i: Union[int, slice]) -> Any:  # type: ignore[override]
        # Only what is asked for: an array can have far more elements than there is room for, if the program stored to few.
        if isinstance(i, slice):
            chosen = range(len(self))[i]
            if not chosen:
                return []
            first = min(chosen[0], chosen[-1])
            found = self._read(first, max(chosen[0], chosen[-1]) + 1)[2]
            return [self._process._from_native(found[n - first]) for n in chosen]
        length = len(self)
        at = i + length if i < 0 else i
        if not 0 <= at < length:
            raise IndexError(f"index {i} out of range for length {length}")
        return self._process._from_native(self._read(at, at + 1)[2][0])

    def __iter__(self) -> Iterator[Any]:
        at = 0
        while part := self[at:at + 4096]:
            yield from part
            at += len(part)


# Functions, because the attributes of an `Object` are its fields in Java, whatever their names.

def class_name(obj: Object) -> str:
    """The class of an object or an array, such as `java.lang.Thread` or `int[]`."""
    return obj._class_name


def address(obj: Object) -> int:
    """The number of an object, as `Call.raw_locals` has it. `Machine.object_at` returns the object."""
    return obj._address


def fields(obj: Object) -> dict[str, Any]:
    """The fields of an object by name, those of superclasses first. If two have the same name, the last one takes precedence. An
    array has none."""
    return obj._fields()

"""A library of native methods (JNI) that the script plays."""

from __future__ import annotations

from typing import TYPE_CHECKING, Any, Callable, Mapping, Optional, Union

from ._errors import DeterminoError, NotModelled
from ._values import to_native

if TYPE_CHECKING:
    from ._process import Process
    from ._thread import Thread
    from ._values import Array, Object


class JavaException(DeterminoError):
    """Raised by a function of a `NativeLibrary`: the native method throws a new Java exception of this class. The class is found
    as the class with the native method finds it, and needs a constructor with one String, or, without a message, one
    without arguments."""

    def __init__(self, class_name: str, message: Optional[str] = None):
        super().__init__(class_name if message is None else f"{class_name}: {message}")
        self.class_name, self.message = class_name, message


class NativeCall:
    """A call of a native method that a thread is in, carried out by the script (`NativeLibrary`, `Thread.native_call`).

    class_name, method, descriptor: the native method, such as "shop.Store", "get", "(JLjava/lang/String;)J".
    receiver: the object it was called on, or None for a static method.
    arguments: their values, as `Process.object_at` has them: numbers, a str for a String, an `Array`, an `Object`, or None.

    What it reads and writes is done by the thread that is in the call. Each `read` or `write` is one memory access that all
    threads see at once, whatever its size; other threads may run between two of them. Accesses to native memory are checked as
    those of Java code are (`Process.check_native_memory`)."""

    def __init__(self, thread: Thread, native: tuple):
        self.thread = thread
        self.class_name, self.method, self.descriptor, on, arguments = native
        process = thread.process
        self.receiver: Optional[Object] = process._from_native(("reference", on))
        self.arguments: list[Any] = [process._from_native(v) for v in arguments]

    @property
    def process(self) -> Process:
        return self.thread.process

    @property
    def _native(self) -> Any:
        return self.thread._world._native

    def read(self, address: int, size: int) -> bytes:
        """Reads `size` bytes of native memory. `int.from_bytes(call.read(a, 8), "little")` is a long as Java wrote it."""
        return self._native.native_loads(self.thread.who, address, size)

    def write(self, address: int, data: bytes) -> None:
        """Writes bytes to native memory."""
        self._native.native_stores(self.thread.who, address, bytes(data))

    def _part(self, array: Array, start: int, count: Optional[int]) -> tuple[int, int]:
        found = self._native.array(self.process._id, array._address)
        if found is None:
            raise ValueError(f"not an array: {array!r}")
        first, each, length = found
        if count is None:
            count = length - start
        if start < 0 or count < 0 or start + count > length:
            raise ValueError(f"elements {start} to {start + count} of an array of {length}")
        return first + start * each, count * each

    def read_array(self, array: Array, start: int = 0, count: Optional[int] = None) -> bytes:
        """The bytes of an array's elements, all of them by default. Start and count are in elements."""
        at, size = self._part(array, start, count)
        return self._native.native_loads(self.thread.who, at, size) if size else b""

    def write_array(self, array: Array, data: bytes, start: int = 0) -> None:
        """Writes bytes into an array of a primitive type, from element `start` on."""
        first, each, length = self._native.array(self.process._id, array._address) or (0, 1, 0)
        if array._class_name.endswith("[][]") or array._class_name[:-2] not in _PRIMITIVE:
            raise ValueError(f"not an array of a primitive type: {array!r}")
        if len(data) % each:
            raise ValueError(f"{len(data)} bytes are no whole number of elements of {each} bytes")
        at, size = self._part(array, start, len(data) // each)
        if size:
            self._native.native_stores(self.thread.who, at, bytes(data))

    def allocate(self, size: int) -> int:
        """Allocates a block of native memory, as `malloc` does, and returns its address."""
        return self._native.native_allocates(self.thread.who, size)

    def free(self, address: int) -> None:
        """Frees a block of native memory, as `free` does."""
        self._native.native_frees(self.thread.who, address)

    def return_value(self, value: Any = None) -> None:
        """The native method returns this value: a number, a bool for a boolean, a str for a new String, bytes for a new byte[],
        an `Object` or `Array` that exists already, or None for null or a method that returns nothing."""
        kind = ("bytes", bytes(value)) if isinstance(value, (bytes, bytearray)) else to_native(value)
        self._native.native_returns(self.thread.who, *kind)

    def throw_exception(self, class_name: str, message: Optional[str] = None) -> None:
        """The native method throws a new exception of this class (`JavaException` says which classes it can be)."""
        self._native.native_throws(self.thread.who, class_name, message)

    def __repr__(self) -> str:
        return f"<{self.class_name}.{self.method}{self.descriptor} in {self.thread}>"


_PRIMITIVE = {"boolean", "byte", "char", "short", "int", "long", "float", "double"}

#: What plays a native method: it has the call and its arguments, and returns the method's result.
Function = Callable[..., object]


class NativeLibrary:
    """A library of native methods whose code is Python functions of the script.

        store = determino.NativeLibrary(jvm, "store")              # for System.loadLibrary("store")
        store.methods["Store.open"] = lambda call, size: call.allocate(size)
        store.methods["Store.get"] = lambda call, handle, at: int.from_bytes(call.read(handle + at, 8), "little")
        world.run()

    process: the process that can load it. Make the library before the program loads it.
    name: the name given to `System.loadLibrary`, or the file name given to `System.load`, without its directory. `*` stands
        for anything, for programs that unpack a library to a file with a random name: `"*store*"`.
    methods: the function for each native method, by "Class.method" with or without the package, or with the descriptor,
        "Class.method(J)V", for one of several. A function gets the `NativeCall` and then the method's arguments, and what it returns
        is the method's result (`NativeCall.return_value`). It raises `JavaException` to throw a Java exception.

    A run calls the function when a thread's turn comes to a native method, and the function does all of the call at once. To
    let other threads run in the middle of a call, hold the thread at the method and use `Thread.native_call` by hand.

    A copy of the world (`World.copy`) uses the same functions, so what they should remember belongs in native memory rather
    than in Python variables. A world with such a library cannot rewind."""

    def __init__(self, process: Process, name: str, methods: Optional[Mapping[str, Function]] = None):
        self.name = name
        self.methods: dict[str, Function] = dict(methods or {})
        process._world._native.plays_library(process._id, name)
        process._world._libraries.setdefault(process._id, []).append(self)

    def _function(self, call: NativeCall) -> Optional[Function]:
        short = call.class_name.rpartition(".")[2]
        for name in (call.class_name, short, short.rpartition("$")[2]):
            for descriptor in (call.descriptor, ""):
                found = self.methods.get(f"{name}.{call.method}{descriptor}")
                if found is not None:
                    return found
        return None


def play(libraries: list[NativeLibrary], call: NativeCall) -> None:
    """Does a native method by the function that one of the process's libraries has for it."""
    for library in libraries:
        function = library._function(call)
        if function is None:
            continue
        try:
            result: Union[object, None] = function(call, *call.arguments)
        except JavaException as e:
            call.throw_exception(e.class_name, e.message)
        else:
            call.return_value(result)
        return
    raise NotModelled(f"native method {call.class_name}.{call.method}{call.descriptor}: no NativeLibrary of the process has a function for it")

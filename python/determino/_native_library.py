"""A library of native methods (JNI) and C functions (`java.lang.foreign`) that the script plays."""

from __future__ import annotations

from collections.abc import Generator
from typing import TYPE_CHECKING, Any, Callable, Mapping, Optional, Union

from ._errors import DeterminoError, NotModelled
from ._values import class_name, to_native

if TYPE_CHECKING:
    from ._process import Process
    from ._thread import Thread
    from ._values import Array, Object


class JavaException(DeterminoError):
    """A Java exception in native code.

    Raised by a function of a `NativeLibrary`: the native method throws a new Java exception of this class. The class is found
    as the class with the native method finds it, and needs a constructor with one String, or, without a message, one
    without arguments."""

    def __init__(self, class_name: str, message: Optional[str] = None):
        super().__init__(class_name if message is None else f"{class_name}: {message}")
        self.class_name, self.message = class_name, message
        #: The exception itself, of one that a call of Java threw (`NativeCall.upcall`).
        self.throwable: Optional[Object] = None


class NativeCall:
    """A call of a native method or a C function that a thread is in, carried out by the script (`NativeLibrary`,
    `Thread.native_call`).

    class_name, method, descriptor: the native method, such as "shop.Store", "get", "(JLjava/lang/String;)J". Of a C function
        `method` is its name, and `class_name` is empty.
    library: of a C function: the name of its `NativeLibrary`.
    receiver: the object it was called on, or None for a static method.
    arguments: their values, as `Process.object_at` has them: numbers, a str for a String, an `Array`, an `Object`, or None. A
        C function has an int for a pointer, and bytes for a struct.

    What it reads and writes is done by the thread that is in the call. Each `read` or `write` is one memory access that all
    threads see at once, whatever its size; other threads may run between two of them. Accesses to native memory are checked as
    those of Java code are (`Process.check_native_memory`)."""

    def __init__(self, thread: Thread, native: tuple):
        self.thread = thread
        (self._kind, self.library, self.class_name, self.method, self.descriptor, on, arguments), self._back = native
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

    def read_c_string(self, address: int) -> bytes:
        """Reads the bytes of a C string, up to the zero that ends it. Each byte is a memory access of its own."""
        found = b""
        while (byte := self.read(address + len(found), 1)) != b"\0":
            found += byte
        return found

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

    def upcall(self, target: Union[int, str], *arguments: object) -> None:
        """The native code calls Java, and the thread runs that call from here on. `target` is one of:

        - a method, "Class.method" or, for one of several, "Class.method(I)V", as JNI's functions call it. Unless it is static,
          the first argument is the object. "Class.<init>" makes a new object.
        - a pointer to a function that Java gave out (`Linker.upcallStub`), as an int.

        A function of a `NativeLibrary` waits for the result with `yield`, and other threads can run meanwhile:

            def sort(call, array, count, compare):
                order = yield call.upcall(compare, array, array + 4)
                yield call.upcall("Progress.done", listener, count)

        If the method throws, `yield` raises a `JavaException`; unless the function catches it, the native method throws the
        same exception. Without a `NativeLibrary`'s function, run the world until the call is over (`is_done`)."""
        method = target if isinstance(target, str) else None
        given = [("bytes", bytes(v)) if isinstance(v, (bytes, bytearray)) else to_native(v) for v in arguments]
        self._native.native_calls_java(self.thread.who, method, 0 if isinstance(target, str) else target, given)

    @property
    def is_done(self) -> bool:
        """Whether a call of Java that this native code made is over, and the native code goes on. `result` has what it gave."""
        return self._back is not None

    @property
    def result(self) -> Any:
        """What the call of Java returned (`upcall`). Raises `JavaException` if it threw."""
        if self._back is None:
            raise ValueError(f"{self!r} has not come back from a call of Java")
        threw, value = self._back
        found = self.process._from_native(value)
        if not threw:
            return found
        message = found["detailMessage"]
        exception = JavaException(class_name(found), message)
        exception.throwable = found
        raise exception

    def return_value(self, value: Any = None) -> None:
        """The native method returns this value: a number, a bool for a boolean, a str for a new String, bytes for a new byte[],
        an `Object` or `Array` that exists already, or None for null or a method that returns nothing. A C function returns
        an int for a pointer, or None for NULL, and bytes for a struct."""
        kind = ("bytes", bytes(value)) if isinstance(value, (bytes, bytearray)) else to_native(value)
        self._native.native_returns(self.thread.who, *kind)

    def set_errno(self, errno: int) -> None:
        """Sets `errno`, for a C function that the program calls with `Linker.Option.captureCallState("errno")`. Other programs
        cannot see it."""
        self._native.native_sets_errno(self.thread.who, errno)

    def throw_exception(self, exception: Union[str, Object], message: Optional[str] = None) -> None:
        """The native method throws a new exception of this class (`JavaException` says which classes it can be), or this one."""
        if isinstance(exception, str):
            self._native.native_throws(self.thread.who, exception, message)
        else:
            self._native.native_rethrows(self.thread.who, exception._address)

    def __repr__(self) -> str:
        return f"<{self.class_name or self.library}.{self.method}{self.descriptor} in {self.thread}>"


_PRIMITIVE = {"boolean", "byte", "char", "short", "int", "long", "float", "double"}

#: What plays a native method or C function: it has the call and its arguments, and returns the result.
Function = Callable[..., object]


class NativeLibrary:
    """A library of native methods, C functions, or both, whose code is Python functions of the script.

        store = determino.NativeLibrary(jvm, "store")              # for System.loadLibrary("store")
        store.methods["Store.open"] = lambda call, size: call.allocate(size)
        store.methods["Store.get"] = lambda call, handle, at: int.from_bytes(call.read(handle + at, 8), "little")
        store.functions["store_size"] = lambda call, store: 8      # for a program that calls it with a Linker
        world.run()

    process: the process that can load it. Make the library before the program loads it.
    name: the name given to `System.loadLibrary`, or the file name given to `System.load` or `SymbolLookup.libraryLookup`,
        without its directory. `*` stands for anything, for programs that unpack a library to a file with a random name:
        `"*store*"`. The name "c" adds functions to the C library, or replaces those that are built in.
    methods: the function for each native method, by "Class.method" with or without the package, or with the descriptor,
        "Class.method(J)V", for one of several. A function gets the `NativeCall` and then the method's arguments, and what it returns
        is the method's result (`NativeCall.return_value`). It raises `JavaException` to throw a Java exception.
    functions: the function for each C function that the program looks up with a `SymbolLookup`, by its name. The program does
        not find other names, or one whose value here is None.

    A run calls the function when a thread's turn comes to a native method, and the function does all of the call at once. To
    let other threads run in the middle of a call, hold the thread at the method and use `Thread.native_call` by hand.

    A copy of the world (`World.copy`) uses the same functions, so what they should remember belongs in native memory rather
    than in Python variables. A world with such a library cannot rewind."""

    def __init__(self, process: Process, name: str, methods: Optional[Mapping[str, Function]] = None,
                 functions: Optional[Mapping[str, Optional[Function]]] = None):
        self.name = name
        self.methods: dict[str, Function] = dict(methods or {})
        self.functions: dict[str, Optional[Function]] = dict(functions or {})
        process._world._native.plays_library(process._id, name)
        process._world._libraries.setdefault(process._id, []).append(self)

    def _function(self, call: NativeCall) -> Optional[Function]:
        if call._kind == "function":
            return self.functions.get(call.method) if self.name == call.library else None
        short = call.class_name.rpartition(".")[2]
        for name in (call.class_name, short, short.rpartition("$")[2]):
            for descriptor in (call.descriptor, ""):
                found = self.methods.get(f"{name}.{call.method}{descriptor}")
                if found is not None:
                    return found
        return None


class Calls:
    """The functions of a world's native libraries that wait for Java: for each thread those it is in, the innermost last."""

    def __init__(self) -> None:
        self._open: dict[tuple[int, int, int], list[Generator[object, Any, object]]] = {}
        #: Of a copy of the world: the original's.
        self._left: dict[tuple[int, int, int], int] = {}

    def copy(self) -> Calls:
        copy = Calls()
        copy._left = {who: self._left.get(who, 0) + len(self._open.get(who, ())) for who in {*self._left, *self._open}}
        return copy

    def play(self, libraries: list[NativeLibrary], call: NativeCall) -> bool:
        """Does a native method or C function, or what is left of it after a call of Java. False if a script does that by hand."""
        who = call.thread.who
        if call.is_done:
            waiting = self._open.get(who)
            if not waiting:
                if self._left.get(who):
                    raise ValueError(f"{call!r} waits for Java in a Python function, which a copy of a world cannot go on with: "
                                     "copy the world before or after the call")
                return False
            self._goes_on(call, waiting[-1])
            return True
        if call._kind == "symbol":
            said = [library.functions[call.method] for library in libraries
                    if library.name == call.library and call.method in library.functions]
            # Without a word of the script's the C library has its own function, or the run stops if that isn't built in.
            has = any(said) if said or call.library != "c" else None
            call._native.native_has(who, has)
            return True
        function = next((f for f in (library._function(call) for library in libraries) if f is not None), None)
        if function is None:
            what = f"C function {call.method}" if call._kind == "function" else f"native method {call.class_name}.{call.method}{call.descriptor}"
            raise NotModelled(f"{what}: no NativeLibrary of the process has a function for it")
        try:
            result = function(call, *call.arguments)
        except JavaException as e:
            self._throws(call, e)
            return True
        if isinstance(result, Generator):
            self._open.setdefault(who, []).append(result)
            self._goes_on(call, result)
        else:
            self._returns(call, result)
        return True

    def _goes_on(self, call: NativeCall, function: Generator[object, Any, object]) -> None:
        try:
            if not call.is_done:
                next(function)
            else:
                try:
                    value = call.result
                except JavaException as e:
                    function.throw(e)
                else:
                    function.send(value)
        except StopIteration as e:
            self._open[call.thread.who].pop()
            self._returns(call, e.value)
        except JavaException as e:
            self._open[call.thread.who].pop()
            self._throws(call, e)
        else:
            if call.thread.native_call is not None:
                raise ValueError(f"the function for {call!r} yields without a call of Java (yield call.upcall(...))")

    @staticmethod
    def _returns(call: NativeCall, result: object) -> None:
        if call.thread.native_call is None:
            raise ValueError(f"the function for {call!r} returned while Java runs: it has to wait with yield call.upcall(...)")
        call.return_value(result)

    @staticmethod
    def _throws(call: NativeCall, e: JavaException) -> None:
        if call._kind == "function":
            raise ValueError(f"the C function {call.method} cannot throw a Java exception") from e
        if e.throwable is not None:
            call.throw_exception(e.throwable)
        else:
            call.throw_exception(e.class_name, e.message)

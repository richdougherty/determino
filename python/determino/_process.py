"""A process of a machine: its threads, memory, compiled code, and garbage collector."""

from __future__ import annotations

import contextlib
from typing import TYPE_CHECKING, Any, Iterable, Iterator, Optional, Union

from ._compiled import Compiled, UncompiledPlace, Way, way_for_class
from ._suggestions import SuggestsNames
from ._determino import COMPILE_CHOICES
from ._errors import NotReached
from ._native_memory import NativeAccessError, NativeBlock, as_block, as_error
from ._points import begins
from ._thread import Hold, Thread, several
from ._usage import HeapUsage, Instruction
from ._values import Array, Object, to_native
from ._views import View, Views
from ._virtual_thread import VirtualThread

if TYPE_CHECKING:
    from ._machine import Machine
    from ._world import World


class Clearable:
    """A reference that the next garbage collection clears, or a finalizer that it has run, together with the object."""

    def __init__(self, process: _ProcessBase, referent: tuple[int, int], reference: tuple[int, int]):
        # Each is the number by which the collector's steps name it, and its address.
        self._object_number, self._reference_number = referent[0], reference[0]
        self.object, self.reference = process.object_at(referent[1]), process.object_at(reference[1])

    def __repr__(self) -> str:
        return f"<{self.object!r} of {self.reference!r}>"


class _ProcessBase(SuggestsNames):
    """What a process and a machine have in common. A machine's methods are those of its first process."""

    _world: World
    #: Machine and process.
    _id: tuple[int, int]

    def _owns(self, thread: Thread) -> bool:
        return thread.who[:2] == self._id

    @property
    def heap_usage(self) -> HeapUsage:
        """The heap of the process's JVM: bytes used, their peak, the limit, and what was allocated of each class."""
        return HeapUsage(*self._world._native.heap_usage(self._id))

    @property
    def _step_id(self) -> str:
        """The process as steps name it, such as "kill 0/1"."""
        return "/".join(map(str, self._id))

    @property
    def main(self) -> Thread:
        return Thread(self._world, (*self._id, 0))

    @property
    def threads(self) -> list[Thread]:
        """Threads that have not finished."""
        return self._own_threads()

    @property
    def virtual_threads(self) -> list[VirtualThread]:
        """The virtual threads of the JVM that were started and have not ended, oldest first, with those that no carrier runs.
        `threads` has only the platform threads, among them the carriers:

            for t in jvm.virtual_threads:
                print(t, t.calls[:3])"""
        return [VirtualThread(self, self.object_at(at), name, state, on, Thread(self._world, carrier) if carrier else None)
                for at, name, state, on, carrier in self._world._native.virtual_threads(self._id)]

    def _own_threads(self) -> list[Thread]:
        return [t for t in self._world.threads if self._owns(t)]

    def thread(self, name: str) -> Thread:
        """The live thread with this name. For a thread that has not started yet, see `begin`; if several share a name, select
        from `threads`, which lists the oldest first."""
        found = [t for t in self._own_threads() if t.name == name]
        if len(found) > 1:
            raise ValueError(f"there are {len(found)} threads named {name!r} on {self}; `threads` contains them, oldest first")
        if found:
            return found[0]
        raise NotReached(f"no thread named {name!r} on {self}; use `begin` to advance until one starts")

    def begin(self, name: str, hold: Union[Hold, Iterable[Hold]] = (), *, max_steps: Optional[int] = 1_000_000_000) -> Thread:
        """Returns the thread with this name at its very beginning. If it has not started yet, runs all non-held threads until it
        begins. For multiple threads, see `begin_all`."""
        return self.begin_all(name, hold=hold, max_steps=max_steps)[0]

    def begin_all(self, *names: str, hold: Union[Hold, Iterable[Hold]] = (), max_steps: Optional[int] = 1_000_000_000) -> list[Thread]:
        """Returns the threads with these names, each held at its very beginning until all have begun, in whatever order they
        start. If `max_steps` steps pass without one starting, none is assumed to start; a program with a large library may need more."""
        named = [(t.name, t) for t in reversed(self._own_threads()) if t.name in names]
        found: dict[Optional[str], Thread] = {name: t for name, t in named if t.is_at(begins())}
        started_earlier = sorted({name for name, _ in named if name} - set(found))
        while missing := [n for n in names if n not in found]:
            ended = self._world.run(until=[begins(n) for n in missing], hold=[*several(hold), *found.values()], max_steps=max_steps)
            if ended.thread is None:
                hint = f"; {', '.join(started_earlier)} started earlier: `thread` returns it" if started_earlier else ""
                others = [name for t in self._own_threads() if (name := t.name) and name not in names]
                hint += f"; there are {', '.join(others)}" if others else ""
                raise NotReached(f"no thread {' or '.join(missing)} started on {self}: {ended}{hint}")
            if self._owns(ended.thread):
                found[ended.thread.name] = ended.thread
            else:
                # A thread of that name in another process: let it past its beginning.
                ended.thread.step()
        return [found[n] for n in names]

    @property
    def status(self) -> Optional[int]:
        """The exit status of the process, or None if it has not ended."""
        return self._world._native.status(self._id)

    def static_field(self, name: str) -> Any:
        """The current value of the static field `Class.field` in memory."""
        found = self._world._native.static_field(self._id, name)
        if found is None:
            raise ValueError(f"no static field {name}, or its class is not loaded yet")
        return self._from_native(found)

    def static_fields(self, name: str) -> dict[str, Any]:
        """The static fields declared by a class as currently held in memory. None of them if the class is not loaded yet."""
        return {field: self._from_native(v) for field, v in self._world._native.statics(self._id, name)}

    def views(self, of: Union[str, Object], part: Union[str, int, None] = None) -> Views:
        """How each thread currently sees one memory location: the static field `views("Class.field")`, the field
        `views(object, "name")`, or the element `views(array, 3)`."""
        if isinstance(of, Object):
            found = self._world._native.views(self._id, str(part), of._address)
        else:
            found = self._world._native.views(self._id, of)
        if found is None:
            raise ValueError(f"no value for {of}{'' if part is None else f', {part}'}")
        return self._views(found)

    def _views(self, found: tuple) -> Views:
        name, address, volatile, in_memory, threads = found
        return Views(name, address, volatile, self._from_native(in_memory), [View(self, *t) for t in threads])

    def pending_views(self, limit: int | None = None, *, include_jdk: bool = True) -> list[Views]:
        """The views of every field and element that the threads may see differently at this moment, by address: some thread has
        a store to it that others cannot see yet, or may still load an older value. Empty with `memory="plain"`.

        A large program has hundreds of thousands of them, since the JVM's own threads have loaded little. `limit` keeps only
        those with the highest addresses, which belong to the newest objects. `include_jdk=False` leaves out fields of the JDK's classes,
        and elements of byte arrays and of arrays of those classes."""
        return [self._views(found) for found in self._world._native.pending_views(self._id, limit, include_jdk)]

    def read_memory(self, address: int, size: int) -> bytes:
        """The bytes at an address, such as an `address_of` or a `NativeBlock.address`, as they are in memory. Stores that have
        not reached memory are not included; `pending_views` lists those. Bytes that nothing has stored to are 0."""
        return self._world._native.read_memory(self._id, address, size)

    @property
    def architecture(self) -> str:
        """The processor architecture as `os.arch` names it, such as "amd64" or "aarch64"."""
        return self._world._native.architecture(self._id)[0]

    @property
    def memory_model(self) -> str:
        """The memory model of the process, such as "x86" or "arm": the `memory` it was started with, without a processor or `-mixed`."""
        return self._world._native.architecture(self._id)[1]

    def address_of(self, of: Union[str, Object], part: Union[str, int, None] = None) -> int:
        """The address of one memory location, named as `views` names it: the static field `address_of("Class.field")`, the
        field `address_of(object, "name")`, or the element `address_of(array, 3)`. `World.last_writer` takes it."""
        if isinstance(of, Object):
            found = self._world._native.address_of(self._id, str(part), of._address)
        else:
            found = self._world._native.address_of(self._id, of)
        if found is None:
            raise ValueError(f"no value for {of}{'' if part is None else f', {part}'}")
        return found

    def references_to(self, object: Object, limit: int = 100) -> list[str]:
        """The places in memory that refer to an object: static fields, fields, and elements, by name, such as `Till.first`,
        `Node@4096.next`, or `Object[3]@4096[1]`. The oldest object's come first, up to `limit`. References in a thread's local
        variables, or in stores that have not reached memory, are not included."""
        return self._world._native.references_to(self._id, object._address, limit)

    @property
    def native_blocks(self) -> list[NativeBlock]:
        """The live blocks of memory outside the heap, by address: those of `Unsafe.allocateMemory`, and so of direct buffers and
        arenas, then the mapped files. The JDK has some of its own."""
        return [as_block(b) for b in self._world._native.native_blocks(self._id)]

    @property
    def native_memory_errors(self) -> list[NativeAccessError]:
        """What the program did wrong with native memory so far, oldest first. See `Machine.check_native_memory`."""
        return [as_error(e) for e in self._world._native.native_errors(self._id)]

    def object_at(self, at: int) -> Any:
        """What a reference points to: None, a str for a String, an Array, or an Object."""
        return self._from_native(("reference", at))

    def change(self, of: Union[str, Object], *rest: Any) -> None:
        """Immediately sets a memory location to another value for all threads: `change("Class.field", 3)`,
        `change(object, "name", "x")`, or `change(array, 3, None)`. A string creates a new String. No step of the program
        performs this change, so subsequent behaviour is no longer what the program alone could do."""
        name, address, value = (of, 0, *rest) if isinstance(of, str) else (str(rest[0]), of._address, rest[1])
        self._world._native.change(self._id, name, address, *to_native(value))

    def _from_native(self, value: tuple[str, Any]) -> Any:
        """A value of the native module as Python's own or as an `Object`: the reverse of `to_native`."""
        kind, v = value
        if kind != "reference":
            return v
        if v == 0:
            return None
        found = self._world._native.thing(self._id, v)
        if found is None:
            raise ValueError(f"no object at {v}")
        if found[0] == "text":
            return found[2]
        return (Array if found[0] == "array" else Object)(Process(self._world, *self._id), v)

    def compile(self, method: str, number: Optional[int] = None, **ways: Way) -> Compiled:
        """Compiles a method with HotSpot's C2, specified as `Main.run` or `Main.run(I)V` when overloaded. Subsequent calls run
        that code, whose loads and stores may be fewer and in another order. As on a real JVM, paths the method has never
        reached are left to the interpreter rather than compiled, so run it once beforehand.

        `ways` controls compilation choices by the names in `determino.COMPILE_CHOICES`: `branch=1` takes way 1 of every such choice,
        or pass a function that receives the description of each choice and returns which way to take. Other choices take way 0.
        `receiver="DirectByteBuffer"` inlines the virtual methods of that class where several classes have the method; add
        `" or a call"` to the name to keep a call for objects of other classes.
        The result reports all choices made, a compilation number that reproduces the same code, and the places left
        uncompiled (`Compiled.uncompiled`)."""
        return self._compile(self._find_method(method), 0, number, ways)

    def compile_c1(self, method: str) -> Compiled:
        """Compiles a method with C1, HotSpot's quick compiler; subsequent calls run that code. It preserves the order of loads and
        stores and leaves no choices. However, a load can return a value the thread itself previously stored to that field,
        even if an intervening volatile load shows that another thread stored something newer (JDK-8391181)."""
        found = self._find_method(method)
        self._world.step(f"quick {self._step_id}/{found}/0")
        return self._compiled(found, 0)

    def disassemble(self, method: str) -> list[Instruction]:
        """The instructions of the method, each with its number in the class file, which the point `Class.method@16` takes."""
        return [Instruction(*i) for i in self._world._native.disassemble(self._id, self._find_method(method))]

    def code(self, method: str) -> str:
        """Human-readable instructions for the method and all compiled versions of it."""
        return self._world._native.code(self._id, self._find_method(method))

    def code_variants(self, method: str, *about: str, max_variants: int = 1000) -> list[int]:
        """Compilation numbers of all distinct code variants C2 can produce when choosing freely in these matters and using
        defaults in others. `determino.COMPILE_CHOICES` has their names. An error if there are more than `max_variants`."""
        for a in about:
            if a not in COMPILE_CHOICES:
                raise ValueError(f"{a!r} is not one of {', '.join(COMPILE_CHOICES)}")
        return self._world._native.compiles(self._id, self._find_method(method), 0, list(about), max_variants)

    def discard_code(self, method: str) -> None:
        """Discards the method's compiled code; threads running it leave it at their next poll or return."""
        self._world.step(f"discard {self._step_id}/{self._find_method(method)}")

    @property
    def intrinsics(self) -> dict[str, str]:
        """JDK methods that have HotSpot intrinsics modelled here, keyed by HotSpot option name, with how each is done:
        "element", "word", "whole", "vector", or "off"; see `intrinsic`. On OpenJ9 also "compiled": compiled code runs OpenJ9's
        own code, and the interpreter the JDK's Java code."""
        return dict(self._world._native.intrinsics(self._id))

    def intrinsic(self, name: str, on: bool = True, steps: str = "element") -> None:
        """Configures whether subsequent calls to a JDK method run HotSpot's intrinsic or, when off, the JDK's Java code (which
        does the same work in many more steps). All intrinsics are enabled initially. `name` is a key from `intrinsics`, a
        method such as `sun.security.provider.SHA2.implCompress0`, or `"all"`. `steps` sets how much of an array is processed
        in one step: `"element"`, `"whole"` (the entire array or block at once, with no other thread interleaving; for
        checksums, digests, ciphers, `BigInteger`, `System.arraycopy`, and zlib), or `"word"` (as many bytes as HotSpot's
        instruction takes and processors do atomically; for `java.util.zip` checksums). `System.arraycopy` also takes `"vector"`: 32 bytes by one vector instruction, whose elements go in any
        order (`Thread.access_element_first`). With `"all"`, only intrinsics that have these steps and are not off change: `intrinsic("all", steps="whole")` suits program
        startup with many libraries, and `steps="element"` suits code under test. To disable an intrinsic from startup, give
        the machine HotSpot's option: `options=["-XX:-UseSHA256Intrinsics"]`.

        On OpenJ9, only the intrinsics that OpenJ9 has are enabled initially, most of them for calls from compiled code only.
        `intrinsic("all", steps="compiled")` restores that, and `on=True` enables HotSpot's code for every caller."""
        self._world.step(f"intrinsic {self._step_id}/{name}/{steps if on else 'off'}")

    def sequentially_consistent(self, on: bool = True) -> None:
        """When enabled, each load and store takes effect immediately for all threads, as on a single processor executing
        operations sequentially; passing False restores the processor behaviour of `memory=`. Sequential execution is one of the
        orders every processor allows and the fastest to run: nothing waits and no stale values are visible. Both modes start
        by flushing all stores to memory, as after `flush_stores`."""
        self._world.step(f"order {self._step_id}/{'plain' if on else 'own'}")

    @contextlib.contextmanager
    def fast_forward(self) -> Iterator[None]:
        """Context manager for parts of a run not under test, such as a server's start:

            with jvm.fast_forward():
                world.run(until="com.acme.Till.pay")

        Within it, execution is `sequentially_consistent`, and each intrinsic that can takes an array whole. Threads still take
        turns, and everything that happens can happen on a real JVM. What is omitted are orders that another run could take
        there. Everything is restored afterwards."""
        before = self.intrinsics
        was_in_order = self._world._native.in_order(self._id)
        self.sequentially_consistent()
        self.intrinsic("all", steps="whole")
        try:
            yield
        finally:
            for name, steps in self.intrinsics.items():
                if steps != before[name]:
                    self.intrinsic(name, on=before[name] != "off", steps=before[name])
            self.sequentially_consistent(was_in_order)

    def _find_method(self, name: str) -> int:
        found = self._world._native.methods(self._id, name)
        if len(found) != 1:
            raise ValueError(f"there are {len(found)} methods matching {name}" + "".join(f"\n  {n}" for _, n in found))
        return found[0][0]

    def _compile(self, method: int, entry: int, number: Optional[int], ways: dict[str, Way]) -> Compiled:
        """entry: the bytecode position where the compiled code begins; 0 but for a loop that a thread is in."""
        for about in ways:
            if about not in COMPILE_CHOICES:
                raise ValueError(f"{about!r} is not one of {', '.join(COMPILE_CHOICES)}")
            if isinstance(ways[about], str) and about != "receiver":
                raise ValueError(f"{about} takes a number or a function: only receiver takes the name of a class")

        is_inlined = False

        def choose(about: str, _: int, what: str) -> int:
            nonlocal is_inlined
            way = ways.get(about, 0)
            if isinstance(way, str):
                found = way_for_class(way, what)
                is_inlined |= found > 0
                return found
            return way(what) if callable(way) else way

        if number is None:
            number = self._world._native.number_for(self._id, method, entry, choose)
            if isinstance(ways.get("receiver"), str) and not is_inlined:
                raise ValueError(f"no call here can have the method of {ways['receiver']} inlined: see `Compiled.choices`")
        elif ways:
            raise ValueError("a number already sets all choices: omit the named arguments")
        self._world.step(f"compile {self._step_id}/{method}/{entry}/{number}")
        return self._compiled(method, entry)

    def _compiled(self, method: int, entry: int) -> Compiled:
        """What was compiled last of a method, from this position on."""
        made = [c for c in self._world._native.compiled(self._id, method) if c[0] == entry]
        left = self._world._native.uncompiled(self._id, method, entry)
        return Compiled(*made[-1], [UncompiledPlace(of, Instruction(*i), why) for of, i, why in left])

    def gc_root_path(self, of: Object) -> list[str]:
        """What keeps an object from being collected: the shortest chain of references from a root to it. Each line is one
        holder, such as a static field, a local, a field, an array element, or a class loader; the last line is the object. Empty if a
        collection can take it. Weak references do not count; soft references do."""
        return self._world._native.gc_root_path(self._id, of._address)

    def clearable_references(self, soft: bool = False) -> list[Clearable]:
        """What the next `collect` clears, in the order in which it reports them."""
        return [Clearable(self, *found) for found in self._world._native.would_go(self._id, soft)]

    def collect(self, soft: bool = False, *, keep: Iterable[Clearable] = (), first: Iterable[Clearable] = ()) -> None:
        """Runs the garbage collector to reclaim unreachable objects on a machine with `gc=True`.

        A JDK thread notifies the program of cleared references, so other threads must be allowed to run (`world.run(...)`, not
        `thread.until(...)`, which runs one thread alone).

        keep: entries from `clearable_references` to retain in this collection, along with everything reachable from them.
        first: references to report first, in this order."""
        for clearable in keep:
            self._world.step(f"keep {self._step_id}/{clearable._object_number}")
        for clearable in first:
            self._world.step(f"first {self._step_id}/{clearable._reference_number}")
        self._world.step(f"collect {self._step_id}{'/soft' if soft else ''}")


class Process(_ProcessBase):
    """A process of a machine. See `Machine.java` to start additional processes."""

    def __init__(self, world: World, machine: int, number: int):
        self._world, self._id = world, (machine, number)

    @property
    def machine(self) -> Machine:
        return self._world._machine(self._id[0])

    @property
    def number(self) -> int:
        """Process index on its machine, counted from 0. Programs see it as one higher: `ProcessHandle.pid()`."""
        return self._id[1]

    @property
    def output(self) -> str:
        """What this process wrote to the console (other processes may write there too)."""
        return self._world._native.output(self._id)

    def kill(self) -> None:
        """Terminates the process immediately without giving its program a say (`kill -9`). Open files are closed, its locks are
        released, and data stored in mapped files remains."""
        self._world.step(f"kill {self._step_id}")

    def terminate(self) -> None:
        """Requests the process to end (`kill` without a signal, or Ctrl-C at the console). A JVM runs its shutdown hooks in
        separate threads alongside the others. Not supported on Windows."""
        self._world.step(f"signal {self._step_id}/15")

    @property
    def command(self) -> list[str]:
        """The program command and arguments used to start the process."""
        return self._world._native.command(self._id)

    @property
    def directory(self) -> str:
        """The working directory of the process."""
        return self._world._native.directory(self._id)

    @property
    def environment(self) -> dict[str, str]:
        """The environment variables that the process was started with."""
        return dict(e.partition("=")[::2] for e in self._world._native.environment(self._id))

    def __eq__(self, other: object) -> bool:
        return isinstance(other, Process) and self._id == other._id and self._world is other._world

    def __hash__(self) -> int:
        return hash(self._id)

    def __repr__(self) -> str:
        return f"<process {self._step_id}>"

"""A thread and what a script does with it."""

from __future__ import annotations

import re
from typing import TYPE_CHECKING, Any, Iterable, Mapping, NamedTuple, Optional, Union

from ._renamed import Renamed
from ._compiled import Compiled, Way
from ._errors import NotReached
from ._native_library import NativeCall
from ._points import Point, as_point, next_line_point
from ._values import Call, to_native

if TYPE_CHECKING:
    from ._failed import FileSyscall
    from ._machine import Machine
    from ._process import Process
    from ._world import Ended, World

#: What a run can hold: a thread, a name or a pattern of live threads, or "disk", "network", "time".
Hold = Union["Thread", str]


def is_pattern(name: str) -> bool:
    """Whether a name given to `hold` is a pattern of names: with `*`, `?`, or `[abc]` in it."""
    return re.search(r"[*?]|\[.+\]", name) is not None


def several(hold: Union[Hold, Iterable[Hold]]) -> list[Hold]:
    """What a script gave as `hold` or `only`, where a single thread or name needs no list around it."""
    return [hold] if isinstance(hold, (str, Thread, Point)) else list(hold)


class AccessSummary(NamedTuple):
    """One value, or one object's monitor, that a thread touched: an entry of `Accesses.places`.

    address: where the value or the object is in the process's memory.
    name: the place as `World.describe` names it, such as `Till@4096.balance` or `Till.open`.
    loads: how often the thread loaded the value. A compare-and-set counts as a load and a store.
    stores: how often the thread stored to it.
    monitor: how often the thread used the object's monitor: locked, unlocked, waited, or notified.
    first: the method and line of the first touch, such as `shop.Till.pay:15`."""

    address: int
    name: str
    loads: int
    stores: int
    monitor: int
    first: str

    def __str__(self) -> str:
        did = [f"{what} {n}" for n, what in ((self.loads, "loads"), (self.stores, "stores"), (self.monitor, "monitor"))
               if n]
        return f"{', '.join(did)} from {self.first}" if self.first else ", ".join(did)


class Conflict(NamedTuple):
    """A place that two threads both touch, where at least one stores or both use the monitor: an entry of
    `Accesses.conflicts_with`. `first` and `second` are each thread's `AccessSummary` of it."""

    name: str
    first: AccessSummary
    second: AccessSummary

    def __str__(self) -> str:
        return f"{self.name}: {self.first} | {self.second}"


class Accesses:
    """What a thread touched on a stretch of its run: the result of `Thread.accesses`.

    thread: the thread's name.
    reached: whether the thread reached one of the points; otherwise it stopped at `max_steps` or could not go on alone.
    steps: the number of steps of the stretch.
    places: an `AccessSummary` for each value and each monitor, ordered by address. Objects that the thread made on the stretch are
    left out, because no other thread had them at the start."""

    def __init__(self, thread: str, reached: bool, steps: int, places: list[AccessSummary]):
        self.thread, self.reached, self.steps, self.places = thread, reached, steps, places

    def conflicts_with(self, other: Accesses) -> list[Conflict]:
        """Returns the places that this stretch and another both touch, where the order of the two threads can matter:
        values that at least one of them stores to, and monitors that both use. Both stretches have to start from the
        same moment of the same world, so that an address means the same object in both."""
        theirs = {t.address: t for t in other.places}
        both = [(mine, theirs[mine.address]) for mine in self.places if mine.address in theirs]
        return [Conflict(a.name, a, b) for a, b in both
                if ((a.loads or a.stores) and (b.loads or b.stores) and (a.stores or b.stores)) or (a.monitor and b.monitor)]

    def __repr__(self) -> str:
        how = "" if self.reached else ", point not reached"
        return f"<{self.thread}: {len(self.places)} places in {self.steps} steps{how}>"


class Thread(Renamed):
    """A thread of a machine's process. It acts as a handle for the thread and reflects its current state."""

    def __init__(self, world: World, who: tuple[int, int, int]):
        self._world = world
        #: Machine, process, and thread, each counted from 0.
        self.who: tuple[int, int, int] = (who[0], who[1], who[2])

    @property
    def machine(self) -> Machine:
        return self._world._machine(self.who[0])

    @property
    def process(self) -> Process:
        machine, process, _ = self.who
        return self._world._process(machine, process)

    @property
    def name(self) -> Optional[str]:
        """The name of the virtual thread that it carries, if any."""
        return self._world._native.thread_name(self.who)

    @property
    def ends_jvm(self) -> bool:
        """Whether the thread has returned from `main` and waits for the other threads to end. Its Thread object has ended; a
        thread dump of a JVM lists the thread as `DestroyJavaVM`, and `World.thread_states` gives it as RUNNABLE."""
        return self._world._native.ends_jvm(self.who)

    @property
    def is_gone(self) -> bool:
        return self._world._native.is_gone(self.who)

    @property
    def can_go(self) -> bool:
        """Whether the thread can perform its next step now. False if it is waiting or has finished."""
        return self._world._native.can_go(self.who)

    @property
    def pending_stores(self) -> int:
        """How many of the thread's stores are not in memory yet."""
        return self._world._native.waiting(self.who)

    @property
    def next_step(self) -> str:
        """The step the thread is about to perform. Operations that concern only the thread itself are `own` and the next
        instruction."""
        step = self._world._native.describe(self._step_id).split(" ", 1)[1]
        calls = self.calls if step.startswith("own ") else []
        return f"own {calls[0].instruction}" if calls else step

    @property
    def native_call(self) -> Optional[NativeCall]:
        """The call of a native method or C function that the thread is in, if a `NativeLibrary` has it; otherwise None. A script that
        holds the thread there can do the call by hand, in parts between which other threads run, and then has it return:

            t = world.run_to("Store.get")
            call = t.native_call
            first = call.read(call.arguments[0], 8)
            world.run(hold=t)
            call.return_value(int.from_bytes(first, "little"))

        The thread's own earlier stores reach memory first, as in a run."""
        found = self._world._native.native_call(self.who)
        if found is None:
            return None
        while self._world._native.waiting(self.who):
            self._world.step(f"drain {self._step_id}")
        # Only now are the arguments of a C function in memory.
        return NativeCall(self, self._world._native.native_call(self.who))

    @property
    def calls(self) -> list[Call]:
        """The thread's active calls, innermost first."""
        return [Call(self.process, c, self.who, n) for n, c in enumerate(self._world._native.calls(self.who))]

    def evaluate(self, expression: str, variables: Optional[Mapping[str, object]] = None, *, call: int = 0) -> Any:
        """The value of a Java expression in one of the thread's active calls, the innermost by default, such as
        `list.size() > 3` or `order.customer().name`. It can use local variables, `this`, fields, classes, and method calls,
        and private members too. `variables` provides more.

        This world does not change: the methods that the expression calls run in a copy, where all other threads stand still.
        If they changed anything, a returned object belongs to that copy. Raises `ValueError` if the expression is wrong, throws
        an exception, or waits for another thread. Not supported: assignments, lambdas, and `new int[3]`."""
        copy = self._world.copy()
        given = [(name, *to_native(value)) for name, value in (variables or {}).items()]
        found = copy._native.evaluate(self.who, call, expression, given)
        world = self._world if copy.state_equals(self._world) else copy
        return type(self)(world, self.who).process._from_native(found)

    def is_at(self, *points: Union[Point, str]) -> bool:
        return self._world._native.is_at(self.who, [as_point(p).words for p in points]) is not None

    def on_stack(self, method: str) -> bool:
        """Whether one of the thread's active calls is of this method, named as a point names it: `Till.pay`,
        `shop.Till.pay`, or with its line, `Till.pay:15`."""
        name, _, line = method.partition(":")
        of, _, wanted = name.rpartition(".")
        for c in self.calls:
            is_class = c.class_name == of or c.class_name.endswith(("." + of, "$" + of))
            if is_class and c.method == wanted and (not line or str(c.line) == line):
                return True
        return False

    def step(self, times: int = 1) -> Thread:
        for _ in range(times):
            if not self.can_go and self._world._plays(self):
                continue
            if not self.can_go:
                own = self._world._native.waiting(self.who)
                hint = "; it is waiting for its own stores to reach memory (use `until` or the machine's `flush_stores()`)" if own else ""
                name = self.name
                raise NotReached(f"thread {self._step_id}{f' {name!r}' if name else ''} cannot continue: next step is {self.next_step}{hint}")
            self._world.step(self._step_id)
        return self

    def until(self, *points: Union[Point, str], next_hit: bool = False, max_steps: int = 10_000_000) -> Thread:
        """Runs this thread alone until it stands at one of these points; it may already stand there unless `next_hit` is true.
        Anything it waits for must already be done, because other threads do not run. Its stores reach memory only when it
        cannot proceed without them. After `max_steps` steps, it is assumed not to get there."""
        if next_hit:
            self.step()
        ended = self._world.run(until=points, only=[self], max_steps=max_steps)
        if not ended:
            raise NotReached(f"{self} did not reach {' or '.join(map(str, points))}: next step is {self.next_step}"
                             + "".join("; " + d for d in ended.diagnostics))
        return self

    def accesses(self, *until: Union[Point, str], max_steps: int = 100_000) -> Accesses:
        """Returns what this thread would touch if it ran alone from here until it stands at one of these points: each value
        it would load or store, and each object whose monitor it would use. The world stays as it is; the thread runs in a
        copy. `Accesses.conflicts_with` compares two such results and lists where the two threads can affect each other, which
        are the places to hold one of them at.

        max_steps: the thread stops after this many steps if it has not reached a point; `Accesses.reached` tells."""
        reached, steps, all = self._world._native.touches(self.who, [as_point(p).words for p in until], max_steps)
        return Accesses(self.name or self._step_id, reached is not None, steps, [AccessSummary(*t) for t in all])

    def next_line(self, into: bool = False, *, all: bool = False, hold: Union[Hold, Iterable[Hold]] = ()) -> Ended:
        """Runs to the next line of source, stepping over or into calls along the way. Runs this thread alone, or with `all`
        threads alongside it."""
        point = next_line_point(self.calls, into)
        return self._world.run(until={self: point}, only=[] if all else [self], hold=hold)

    def step_out(self, *, all: bool = False, hold: Union[Hold, Iterable[Hold]] = ()) -> Ended:
        """Runs until the current call has returned to its caller. Runs this thread alone, or with `all` threads alongside it."""
        calls = self.calls
        # The first is called by a method that the JVM makes up, which is of no class.
        if len(calls) < 2 or not calls[1].class_name:
            raise NotReached(f"{self} is in its root frame and cannot return; run it to completion")
        point = Point("next", len(calls) - 1, 0)
        return self._world.run(until={self: point}, only=[] if all else [self], hold=hold)

    def reverse_next_line(self) -> Thread:
        """Steps back to the beginning of the previous source line, in the same call or its caller. From within a line, steps back
        to its beginning. Only with `world.history`."""
        return self._step_back("line")

    def reverse_step_into(self) -> Thread:
        """Steps back to the last source line that the thread began, in any call: from the line after a call, into the method that
        was called. Only with `world.history`."""
        return self._step_back("line into")

    def reverse_step(self) -> Thread:
        """Steps back to before the thread's last step: a memory access, a lock, or a system operation. Only with `world.history`."""
        return self._step_back("step")

    def reverse_step_out(self) -> Thread:
        """Steps back to where the current call was made: the thread stands before the call, in the method that made it. Only
        with `world.history`."""
        return self._step_back("call")

    def replay_next_line(self, into: bool = False) -> Thread:
        """Replays forward through rewound history to this thread's next source line, stepping over or into calls. All threads act
        as they did. If the thread comes to no further line, raises `NotReached`, and the world is at the end of its history."""
        return self._replay_to(next_line_point(self.calls, into) if self.calls else Point("text", ""), "line")

    def replay_step(self) -> Thread:
        """Replays forward through rewound history to before this thread's next step, as `replay_next_line`."""
        return self._replay_to(Point("text", ""), "step")

    def replay_step_out(self) -> Thread:
        """Replays forward through rewound history until the current call has returned, as `replay_next_line`."""
        return self._replay_to(Point("next", len(self.calls) - 1, 0), "return")

    def _replay_to(self, point: Point, what: str) -> Thread:
        if not self._world.replay_continue({self: point}):
            raise NotReached(f"{self}: no later {what} in history")
        return self

    def _step_back(self, by: str) -> Thread:
        self._world._require_history()
        if not self._world._native.goes_back(self.who, by):
            raise NotReached(f"{self}: its caller is not in history" if by == "call" else f"{self}: no earlier {by.split()[0]} in history")
        return self

    def run_alone(self) -> Thread:
        """Runs this thread alone until it waits or finishes."""
        self._world.run(only=[self], hold=["time"])
        return self

    def defer(self) -> Thread:
        """Defers the load or store the thread stands before so it happens after what follows it. Applies to an ARM processor; if
        the processor cannot reorder it here, NotReached. A compare-and-set after it forces the store out, unless that is put
        off too."""
        later = f"later {self._step_id}"
        if later not in self._world.possible_steps():
            raise NotReached(f"{self} cannot defer {self.next_step}")
        self._world.step(later)
        return self

    def load_older(self, back: int = 1) -> Thread:
        """Performs a load that returns a value from a given number of writes earlier rather than the newest value; if the processor
        cannot provide it here, NotReached."""
        older = f"older {self._step_id}/{back}"
        if older not in self._world.possible_steps():
            raise NotReached(f"{self} cannot read a stale value at {self.next_step}")
        self._world.step(older)
        return self

    def access_high_first(self) -> Thread:
        """On a 32-bit processor, loads or stores the high half first of the plain long or double access the thread stands
        before; the next step accesses the other half. If the thread does not stand before such an access, or stands before
        one that can be put off (which handles it), NotReached."""
        high = f"high {self._step_id}"
        if high not in self._world.possible_steps():
            raise NotReached(f"{self} is not at a split 64-bit access; next step is {self.next_step}")
        self._world.step(high)
        return self.step()

    def access_element_first(self, number: int) -> Thread:
        """Within a vector instruction, loads or stores this element now instead of the lowest one left; 0 is the lowest of the
        vector. If the thread is in no vector instruction or the element is done, NotReached. Vector instructions come from
        `Machine.compile` with `vector=1` and from `Machine.intrinsic` with `steps="vector"`."""
        try:
            self._world.step(f"element {self._step_id}/{number}")
        except ValueError:
            raise NotReached(f"{self} is not at element {number} of a vector; next step is {self.next_step}") from None
        return self.step()

    def partial_io(self, count: int) -> Thread:
        """On Linux, performs the next `count` bytes of the file read or write the thread stands before and pauses in the middle,
        so others see what has been written so far. If that cannot happen, NotReached: there are no more than `count` bytes, or
        an extending file would not end on a page boundary."""
        if not self._world._native.step(f"partly {self._step_id}/{count}"):
            raise NotReached(f"{self} cannot perform {count} bytes of {self.next_step}")
        return self

    def compile_loop(self, number: Optional[int] = None, **ways: Way) -> Compiled:
        """Runs this thread alone until the loop it is in begins again; HotSpot's C2 then compiles the loop and what follows it,
        and the thread switches to that code. See `Machine.compile` for accepted arguments."""
        loop = self._world._native.until_a_loop(self.who)
        if loop is None:
            raise NotReached(f"{self} exited the method or blocked before the next loop iteration; next step is {self.next_step}")
        compiled = self.process._compile(*loop, number, ways)
        self._world.step(f"over {self._step_id}")
        return compiled

    def until_it_can_fail(self, what: str) -> Thread:
        """Runs this thread alone until it stands before a call ("stack"), a new object ("heap"), the start of a thread
        ("start"), or a "system call"; `fail` can then make that operation fail."""
        if not self._world._native.until_it_can_fail(self.who, what):
            raise NotReached(f"{self} did not reach target; next step is {self.next_step}")
        return self

    def fail(self, error: str = "") -> None:
        """Makes the operation the thread stands before fail: a method call as if the stack ended there, a new object as if
        the heap were full, a thread start as if the system had no more threads. A system call fails with the given error,
        such as `fail("EIO")`, and has no effect; `possible_errors` lists the usual ones."""
        self._world.step(f"fail {self._step_id}" + (f"/{error}" if error else ""))

    def force_return(self, value: object = None) -> None:
        """Makes the thread return from the method that it is in, without the rest of it, as "Force Return" in a debugger does. At the
        start of a method, the call does nothing:

            world.run_to("Mailbox.offer").force_return(True)

        value: what the method returns: a number, a boolean, a string, an object, or None for null. A method with a primitive type
            returns 0 or false for None.

        The lock of a `synchronized` method is released, or not taken at the start of one. `finally` blocks do not run, and the
        thread cannot return from within a `synchronized` block. `world.each_skipped_call` tries it at each call of a method."""
        self._world._native.force_return(self.who, *((None, None) if value is None else to_native(value)))

    def repeat_call(self) -> None:
        """At the start of a method: the thread makes this call twice, one after the other, with the same arguments, and goes on with what
        the second returns. If the first throws an exception, there is no second.

            world.run_to("Orders.receive").repeat_call()

        A constructor cannot be repeated. `world.each_repeated_call` tries it at each call of a method."""
        self._world._native.repeat_call(self.who)

    def detach_call(self, return_value: object = None) -> Thread:
        """At the start of a method: a new thread makes this call, and this one returns from it at once, as if the call were done. Returns
        the new thread, which stands before the call. So a message can arrive late while its sender goes on:

            late = world.run_to("Mailbox.offer").detach_call(return_value=True)
            world.run(hold=[late])

        return_value: what this thread's call returns, as `force_return` takes it.

        The new thread is a daemon thread of the JVM, named `detached call`. If the call throws an exception, that is the new thread's,
        and nobody catches it. A constructor cannot be detached. `world.each_delayed_hit(..., detach=True)` tries it at each call of
        a method."""
        # What can't be done is found out in a copy, before anything has changed.
        Thread(self._world.copy(), self.who).repeat_call()
        Thread(self._world.copy(), self.who).force_return(return_value)
        native = self._world._native
        # Not by `evaluate`, which changes nothing here.
        new = [("it", *native.evaluate(self.who, 0, 'new java.lang.Thread("detached call")', []))]
        native.evaluate(self.who, 0, "it.setDaemon(true)", new)
        there = {t.who for t in self._world.threads}
        native.evaluate(self.who, 0, "it.start()", new)
        [other] = [t for t in self._world.threads if t.who not in there]
        other.until("Thread.run")
        native.give_call(self.who, other.who)
        self.force_return(return_value)
        return other

    def throw_exception(self, exception: str, message: Optional[str] = None) -> None:
        """Makes the thread throw an exception where it stands, in place of the instruction it stands before, as "Throw Exception" in a
        debugger does: at the start of a method, the method throws it and does nothing.

            world.run_to("Kitchen.cook").throw_exception("java.util.concurrent.RejectedExecutionException", "no thread left")

        exception: the full name of a class that the method where the thread stands can load. The exception is made by the
            constructor that takes a message, or by the one without parameters.
        message: its message.

        At the start of a `synchronized` method, the thread takes the lock first."""
        if self.next_step.startswith(("lock ", "try lock ")) and self.can_go:
            self.step()
        try:
            self._world.step(f"throw {self._step_id}/{exception}" + (f": {message}" if message is not None else ""))
        except ValueError as e:
            raise ValueError(f"cannot throw {exception} here: {'the thread is gone' if self.is_gone else self.next_step}") from e

    @property
    def file_syscall(self) -> Optional[FileSyscall]:
        """What the system call that the thread stands before changes on the disk, or `None` if it is none that does. Its
        number is 1."""
        from ._failed import told
        call = self._world._native.file_syscall(self.who)
        return told(self._world, 1, call) if call else None

    @property
    def possible_errors(self) -> list[str]:
        """Errors the system call that the thread stands before commonly returns on this system, the most likely first.
        Empty if the thread is not at a system call that can fail."""
        return self._world._native.possible_errors(self.who)

    def short_io(self, count: int) -> None:
        """Performs the read or write the thread stands before, but transfers at most `count` bytes, as systems may do. If it
        transfers no more than that anyway, NotReached."""
        if not self._world._native.step(f"short {self._step_id}/{count}"):
            raise NotReached(f"{self} cannot transfer only {count} bytes in {self.next_step}")

    def delay(self, seconds: float) -> None:
        """Makes the system call that the thread is about to make (such as a read or name lookup) take this long. The call
        takes effect when that time elapses; until then, the thread stays blocked in it. 0 ends the delay. If the thread is
        not paused before a failable system call, raises `NotReached`."""
        if seconds < 0:
            raise ValueError("delay cannot be negative")
        if not self._world._native.step(f"delay {self._step_id}/{round(seconds * 1e9)}"):
            raise NotReached(f"{self} is not at a system call: next step is {self.next_step}")

    def spurious_wakeup(self) -> None:
        """Ends the park or `Object.wait` this thread is in for no reason, as Java allows. The thread's own step comes next."""
        if not self._world._native.step(f"wake {self._step_id}"):
            raise NotReached(f"{self} is not waiting: next step is {self.next_step}")

    @property
    def dead_locals(self) -> list[DeadLocal]:
        """Local variables that hold an object and are no longer read. In compiled code, they do not hold the object.
        `DeadLocal.safepoint` says whether a real JVM could collect at this step."""
        process, calls = self.process, self.calls
        found = []
        for frame, local, method, address, safepoint in self._world._native.idle(self.who):
            names = [name for name, number in calls[len(calls) - 1 - frame]._names if number == local]
            found.append(DeadLocal(frame, local, method, process.object_at(address), names[0] if names else None, safepoint))
        return found

    def clear_local(self, local: DeadLocal) -> None:
        """Releases the object held by such a local variable, as compiled code does, so garbage collection can collect it."""
        self._world.step(f"forget {self._step_id}/{local.frame}/{local.local}")

    @property
    def _step_id(self) -> str:
        """The thread's next step as `World.step` takes it. Others have a word before it: "fail 0/0/1"."""
        return "/".join(map(str, self.who))

    def __eq__(self, other: object) -> bool:
        return isinstance(other, Thread) and (self.who, self._world) == (other.who, other._world)

    def __hash__(self) -> int:
        return hash(self.who)

    def __repr__(self) -> str:
        name = self.name
        return f"<thread {self._step_id}{f' {name!r}' if name else ''}{', gone' if self.is_gone else ''}>"


class DeadLocal:
    """A local variable that holds an object and is no longer read.

    frame: counted from the outermost, 0.
    name: the variable's name, if the class file has it (`javac -g`) and it is in scope.
    safepoint: what lets a real JVM collect garbage at this step, with `method` compiled if the JVM is HotSpot: `"call"`,
        `"method entry"`, `"loop back edge"`, `"return"`, `"branch"`, `"allocation"`, `"monitor enter"`, `"class linking"`, or
        `"uncommon trap"`. None if it cannot collect here: compiled code has no safepoint at this step."""

    def __init__(self, frame: int, local: int, method: str, held: object, name: Optional[str] = None,
                 safepoint: Optional[str] = None):
        self.frame, self.local, self.method, self.object = frame, local, method, held
        self.name, self.safepoint = name, safepoint

    def __repr__(self) -> str:
        at = f"safepoint: {self.safepoint}" if self.safepoint else "not at a safepoint"
        return f"<local {self.name or self.local} of {self.method} holds {self.object!r}, {at}>"

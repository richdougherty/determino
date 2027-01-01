"""A debugger like jdb and gdb, for all of a world: its programs, its memory, its disks, and its network.

It can also go back: each command begins with a copy of the world, and `undo` returns to one."""

from __future__ import annotations

import argparse
import collections
import difflib
import enum
import os
import re
import shlex
import sys
from typing import Callable, NamedTuple, Optional

import determino
from determino import jdb
from determino import Array, NativeMemoryError, NotModelled, NotReached, Object, Thread, World, address, fields
from determino import _export, _state
from determino._conditions import holds, message
from determino._expressions import Refused, Scope
from determino._names import Names, near
from determino._options import add_machine_options, print_any_letter
from determino._points import Point, as_point, points_by_thread, typed
from determino._reached import is_jdk_class
from determino._thread import is_pattern

HELP = """\
inspect
  threads (t)            list all threads; `thread N` selects one
  where (w) [N]          print the stack trace of a thread; `up` and `down` select a frame
  list (l)               print the source around the current line, if found beside the classes or in a --source directory
  locals                 print the local variables of the selected frame
  print (p) EXPR         print a local by name (javac -g) or as #1, Class.field, or @ADDRESS; then .field and [index]
  set EXPR = VALUE       assign to a local variable, a field or an array element
  visibility EXPR        show a memory location as each thread sees it: the values its next load may return, and pending stores
  gcroot EXPR            show the path from a GC root (static field, local variable, ...) to an object
  stop-reason            show why execution stopped: program ended, deadlock, only timed waits left, or threads blocked with
                         nothing to wake them; for each waiting thread, the monitor or lock and its owner
  info [NAME] [TEXT]     print a component: {components}; with TEXT, only matching lines
  state [PATH] [DEPTH]   print the world's internal state at a path, such as `state machines/0/disk 2`; `/` separates keys
                         and indexes, DEPTH limits nesting

run
  stepi (si) [COUNT]     execute the next steps of the current thread, each a single memory access, lock operation or system call
  next (n) [COUNT] [all]   step over to the next source line; with `all`, other threads run too
  step (s) [COUNT] [all]   step to the next source line, into calls
  finish (o) [all]       run until the current method returns
  until (u) POINT...     run only the current thread until it reaches a point
  continue (c) [POINT...]   run all threads that are not held until a point or breakpoint is reached, or no thread can run
                         (a thread already at the point first moves past it)
  profile [POINT...]     like `continue`, then print the steps spent in each method
  suspend N..., resume N...   suspend or resume threads. `suspend disk`: unsynced writes stay in the page cache;
                         `suspend network`: sent data stays in flight until `execute arrive ...` or `execute deliver ...`;
                         `suspend time`: the clock does not advance
  chaos SEED, chaos off  make `continue` use a random but legal schedule: random thread switches, delayed stores and network data,
                         short reads and writes, early and late timeouts
  policy [WORD=VALUE...] show or set what `continue` does wherever you don't decide: `policy quantum=100 network=delayed`,
                         `policy chaos=7 threads=round-robin`; `policy default` resets it
  steps                  list all possible next steps: threads, pending stores, disk, packets, time
  execute STEP           execute one of these steps
  drain [N...]           flush the pending stores of these threads to memory
  flush                  flush all pending stores of the machine, and make all threads see them
  fail [ERROR]           make the current thread's next operation fail: a call, an allocation, a thread start, or a system
                         call with this error, such as EIO
  delay SECONDS          delay the system call that the current thread is about to make; 0 cancels the delay
  stdin TEXT             write a line to the program's standard input

environment and faults, on the current machine
  tick SECONDS           advance time
  skew-clock SECONDS     shift the wall clock forward, or back if negative
  power-cycle            cut the power and restart the machine with the data that reached its disk
  disk-space PAGES       limit free disk space to this many 4096-byte pages; `disk-space all` removes the limit
  disk-latency SECONDS   set the time of each call that waits for the drive, such as `FileChannel.force`; 0 removes it
  disk-bandwidth BYTES   limit how many bytes the drive writes per second; `disk-bandwidth all` removes the limit
  open-files COUNT       limit open files and sockets per process; `open-files default` restores 1024
  native-memory MODE     handle wrong uses of off-heap memory: `stop` ends the run, `report` records them (see `info native`);
                         with `reuse`, freed addresses are allocated again; with `uninitialized`, reading unwritten bytes is an error
  disconnect N, reconnect N   cut or restore the network link to machine N, in both directions
  latency N SECONDS      set the latency of the link to machine N, in both directions; 0 removes it
  bandwidth N BYTES      limit the link to machine N to this many bytes per second in each direction; `none` removes the limit
  kill [N], term [N]     send SIGKILL or SIGTERM to process N; without N, to the current thread's process
  faults [N | STEP]      list the faults that can be injected now, by category: NETWORK, CALL, THREAD, PROCESS, MACHINE; with
                         a number or step from the list, inject that fault
  partition 0,1 2        cut every link between machines of different groups; a machine in no group is isolated
  heal                   reconnect all links
  flip-bit FILE BYTE [BIT]   flip one bit of a file on the drive; BIT is 0 to 7
  gc [soft]              run the garbage collector; with `soft`, also clear soft references
  empty line             repeat the last command

changes and causes
  changes [NAME] [all]   show what the last command changed: memory, new objects, threads, console output; with NAME, changes
                         since that snapshot. Changes by JDK code to JDK classes are only counted, unless `all` is given
  last-write EXPR        show the last write to a static field, an object's field or an array element: thread, line and step
  allocation-site EXPR   show where an object was allocated: thread, line and step
  references (refs) EXPR   list the fields and array elements that refer to an object, without local variables
  accesses POINT...      list what the current thread would load, store and lock if it ran alone to a point; changes nothing
  conflicts THREAD POINT...   list the conflicts between the current thread and another, each running to a point: values that
                         one writes and the other uses, and monitors that both enter
  timeline [WIDTH]       draw when each thread ran since the run began, and when it was runnable, blocked, or waiting
  access-log FIELD [COUNT]   list the last 20 or COUNT loads and stores of a field such as Till.balance since the run began, with
                         thread, line and value, and whether a load was stale; `access-log store Till.balance` for stores only
  unpaired-calls ACQUIRE RELEASE
                         list the calls of one method without the other, such as `shop.Pool.borrow shop.Pool.giveBack`
  unsynced-outputs       list what a thread sent or printed after it wrote to a file, while a power failure would still have undone
                         that write
  missed-notifications   list the threads that wait for a notification that came before they waited; `missed-notifications all` also
                         lists those that wait inside the JDK, such as at an empty queue
  lock-order-inversions  list the threads that acquire the same locks in different orders, which can deadlock;
                         `lock-order-inversions all` also lists those that a common lock keeps apart
  leaked-files           list the files and sockets that the program can no longer close, with the line that opened each;
                         `leaked-files all` lists all that are open
  stale-loads            list the loads since the run began that returned an older value than another thread had stored, each with
                         the store that it missed
  traffic [PORT [COUNT]]   list the last 20 or COUNT reads and writes on TCP connections, with thread and line; with PORT, only
                         connections of that port
  tag EXPR NAME          name an object; the name is printed after its address. `tag` alone lists the names
  untag NAME             remove a name
  trace on, trace off    record who writes and allocates, for `last-write`, `allocation-site`, `traffic` and `changes`;
                         turning it on again records from then on

breakpoints
  a POINT is one of: Class.method   Class.method:12   Class:12   store Class.field   load Class.field   swap ...   lock Class   new Class
  break (b) [POINT]      set a breakpoint; without a point, list all. `delete N` removes one
  break POINT if EXPR    stop there only when the Java expression is true
  break POINT log TEXT   print the text there and go on, with the value of each {{expression}} in it; also after `if EXPR`
  watch Class.field      break before each write to a field, of any object; `watch changes Class.field`: only before
                         writes that change its value
  catch [CLASS]          break before an exception of this class or a subclass is thrown, or any exception; `catch off` ends this
  until-thread [NAME]    run until a thread with this name starts

reverse execution
  reverse-next (rn) [COUNT]
                         step back over to the previous source line
  reverse-step (rs) [COUNT]
                         step back to the previous source line, into calls
  reverse-finish (rf) [COUNT]
                         run back to the call of the current method
  reverse-stepi (rsi) [COUNT]
                         undo the current thread's last steps
  reverse-continue (rc) [POINT...]
                         run back to the last time a thread was at a point or breakpoint;
                         `reverse-continue store Class.field` finds the last write
  replay-continue [POINT...], replay-next [COUNT], replay-stepi [COUNT], replay-finish
                         run forward again through recorded history, with the same schedule
  undo [COUNT]           undo the last command that changed something
  snapshot NAME, restore NAME   save a snapshot, or return to it; `snapshot` alone lists the snapshots and their step counts
  bookmark NAME [NOTE]   name the current moment of the history, with the current thread and a note. `save` saves bookmarks too;
                         `bookmark` alone lists them
  goto-bookmark NAME     go back or forward to a bookmark; `delete-bookmark NAME` removes it

session
  save FILE, load FILE   save or load the session: the world and its history
  script                 print the session as a script of steps and runs, which `World.replay` accepts
  save-commands FILE     write the commands so far to a file for --commands
  export-test FILE       write a test that repeats the session, in Python (`test_till.py`) or for JUnit (`TillTest.java`).
                         It asserts what was printed since the last command that changed something
  machine N              select another machine
  quit (q)"""

#: What `suspend` takes besides threads.
PARTS = ("disk", "network", "time")
#: The parts of a world that `faults` lists faults under, in its order.
FAULT_PARTS = ("network", "call", "thread", "process", "machine")
#: So many commands can be gone back over.
MAX_UNDO = 100
#: Steps of one `continue`: a few seconds.
MAX_STEPS = 10_000_000
#: So many lines of each part of `changes`.
MAX_CHANGES = 200
#: The name of the thread that has returned from `main` and waits for the others to end, in a thread dump of a JVM.
DESTROYS = "DestroyJavaVM"


#: The words that a point written as text can begin with, before a name.
#: So many places `accesses` lists.
TOUCHES = 40

POINT_WORDS = ("returns", "throws", "new", "begins", "outputs", "load", "store", "swap", "lock", "try", "unlock", "wait",
               "woken", "again", "notify", "reads", "writes", "changes")


class Debugger:
    def __init__(self, world: World, source: Optional[str] = None, say: Callable[[str], None] = print,
                 made: Optional[_export.Made] = None, observes: bool = True):
        self.world, self.source, self.out = world, source, say
        world.history = True
        #: Whether the session can say who stored a value and who made an object.
        self.observes = observes
        #: It finds that out when it is asked, by doing the run again: the world itself isn't observed. Not once `trace off`
        #: and `trace on` have said from when on.
        self.replays = can_replay(world)
        world.observe(self.is_observed)
        #: The names given to objects by machine, process and address, each with what tells that it is still that object.
        self.tags: dict[tuple[int, int, int], tuple[str, tuple]] = {}
        self.who = at_work(world).who
        self.number = self.who[0]
        self.call = 0
        self.points: list[determino.Point] = []
        self.held: set[tuple[int, int, int]] = set()
        self.held_parts: set[str] = set()
        self.undo: list[tuple] = []
        self.kept: dict[str, tuple] = {}
        #: The classes of exceptions that `continue` stops before; an empty name is any class.
        self.catches: list[str] = []
        #: What goes with a breakpoint, if anything.
        self.conditions: dict[determino.Point, str] = {}
        self.logs: dict[determino.Point, str] = {}
        self.names = Names()
        self.recorded: list[str] = []
        self.printed = {m.number: len(m.console) for m in world.machines}
        self.last = ""
        #: For `test`: what the session began with, what was done since then, how the last of it is said with the library, and
        #: what was printed since.
        self.made = made
        self.before = world.script()
        self.did: list[_export.Did] = []
        self.there: frozenset[tuple[int, int, int]] = frozenset()
        self.how: Optional[list[_export.How]] = None
        self.asked: list[_export.Asked] = []

    # What it is about

    @property
    def is_observed(self) -> bool:
        """Whether the world is observed as it goes, here and wherever the session goes back to."""
        return self.observes and not self.replays

    @property
    def notes(self):
        """The world as it is, with who stored each value and made each object, if the session can say."""
        native = self.world._native
        return native.replay_observed() if self.observes and self.replays else native

    @property
    def machine(self) -> determino.Machine:
        return self.world.machines[self.number]

    @property
    def thread(self) -> Thread:
        return Thread(self.world, self.who)

    @property
    def scope(self) -> Scope:
        """The call that is looked at, for the names in an expression."""
        return Scope(self.thread, self.call)

    @property
    def held_threads(self) -> list[Thread]:
        return [Thread(self.world, who) for who in sorted(self.held)]

    @property
    def all_held(self) -> list[determino.Hold]:
        return [*self.held_threads, *sorted(self.held_parts)]

    def threads_named(self, words: list[str]) -> list[Thread]:
        """`1` is thread 1 of the first process here, `0/0/1` the same with its machine and process, or a name."""
        if not words:
            return [self.thread]
        found = []
        for word in words:
            if re.fullmatch(r"\d+(/\d+/\d+)?", word):
                who = tuple(map(int, word.split("/"))) if "/" in word else (self.number, 0, int(word))
            else:
                who = next((t.who for t in self.machine.threads if t.name == word), None)
            if who is None or Thread(self.world, who).is_gone:
                raise Refused(f"there is no thread {word}")
            found.append(Thread(self.world, who))
        return found

    def say(self, text: str) -> None:
        """Prints a line, each object in it with its tag."""
        self.out(self.named(text))

    def state(self) -> tuple:
        return self.world.copy(), self.number, self.who, (set(self.held), set(self.held_parts)), dict(self.printed), len(self.recorded)

    def back_to(self, state: tuple) -> None:
        world, self.number, self.who, held, printed, n = state
        # It may be gone back to again.
        self.world, self.printed, self.call = world.copy(), dict(printed), 0
        self.world.observe(self.is_observed)
        self.held, self.held_parts = set(held[0]), set(held[1])
        del self.recorded[n:]

    # Commands

    def command(self, line: str) -> bool:
        """Does it. False: that was the end."""
        line = line.strip() or self.last
        if not line:
            return True
        self.last = line
        try:
            words = words_of(line)
        except ValueError as e:
            self.say(str(e))
            return True
        if words[0] in QUIT:
            return False
        command = COMMANDS.get(full_name(words[0]))
        if command is None:
            found = difflib.get_close_matches(words[0], [*COMMANDS, *QUIT], n=3, cutoff=0.5)
            self.say(f"unknown command {words[0]!r}{'; near matches: ' + ', '.join(found) if found else ''}; try help")
            return True
        effect = effect_of(command, words[1:])
        changes_world = effect in (Effect.WORLD, Effect.HISTORY)
        state = self.state() if changes_world else None
        if changes_world:
            self.catch_up()
            self.there = frozenset(t.who for t in self.world.threads)
        self.how = None
        done = True
        try:
            command.run(self, words[1:])
        except (Refused, NotReached, NotModelled, NativeMemoryError, ValueError, IndexError, KeyError, TypeError, OverflowError, OSError) as e:
            kind = "not modelled: " if isinstance(e, NotModelled) else ""
            self.say(f"{kind}{e}")
            # These two went on until then.
            done = isinstance(e, (NotModelled, NativeMemoryError, NotReached))
        if done and effect in (Effect.WORLD, Effect.SESSION):
            self.recorded.append(line)
        if state is not None:
            self.catch_up(self.how if done else None)
            # A command that was refused and changed nothing leaves nothing to undo.
            if done or not self.world.state_equals(state[0]):
                self.undo.append(state)
                del self.undo[:-MAX_UNDO]
            self.show_console()
        return True

    def output_of(self, line: str, thread: Thread, call: int) -> str:
        """Does a command as if this thread and this call had been chosen, and returns what it says."""
        self.who, self.number, self.call = thread.who, thread.who[0], call
        out = self.out
        said: list[str] = []
        self.out = said.append
        try:
            self.command(line)
        finally:
            self.out = out
        return "\n".join(said)

    def catch_up(self, how: Optional[list[_export.How]] = None) -> None:
        """Notes what has been done since the last time, which `how` says, and forgets what was gone back over."""
        script, at, n = self.world.script(), len(self.before), 0
        while n < len(self.did) and script[at:at + len(self.did[n].lines)] == self.did[n].lines:
            at += len(self.did[n].lines)
            n += 1
        is_shorter = n < len(self.did)
        del self.did[n:]
        lines = script[at:]
        if not lines and not is_shorter:
            return
        self.asked = []
        if lines:
            threads = [t for t in self.world.threads if t.name]
            count = collections.Counter((t.who[:2], t.name) for t in threads)
            names = {t.who: t.name for t in threads if t.name and count[t.who[:2], t.name] == 1}
            t = self.thread
            note = f"{t.name or t} is at {t.calls[0]}: {t.next_step}" if is_shorter and not t.is_gone and t.calls else ""
            there = None if how is None or is_shorter else self.there
            self.did.append(_export.Did(lines, None if is_shorter else how, names, note, there))

    def show_console(self) -> None:
        for m in self.world.machines:
            new = m.console[self.printed.get(m.number, 0):]
            self.printed[m.number] = len(m.console)
            for line in new.splitlines():
                # As the program printed it: no tag is put into it.
                self.out(f"console {m.number}| {line}")

    def do_help(self, words: list[str]) -> None:
        text = HELP.format(components=" ".join(determino.COMPONENTS))
        if not words:
            return self.say(text)
        # Of one command: its line and the lines that go on from it.
        name, found, within = full_name(words[0]), [], False
        for line in text.splitlines():
            first = re.match(r"  (\S.*?)(?:   |$)", line)
            within = name in re.findall(r"[\w-]+", first[1]) if first else within and line.startswith("   ")
            if within:
                found.append(line)
        self.say("\n".join(found) if found else f"no command {words[0]!r}; `help` lists them all")

    def do_threads(self, _: list[str]) -> None:
        for t in self.world.threads:
            mark = "*" if t.who == self.who else " "
            how = "held" if t.who in self.held else "" if t.can_go else "waits"
            if self.world._native.is_scripted(t.who[:2]):
                # It has no program to stand anywhere in.
                self.say(f"{mark}{'/'.join(map(str, t.who))} {name_of(t)}")
                continue
            where = t.calls[0] if t.calls else "about to begin"
            self.say(f"{mark}{'/'.join(map(str, t.who))} {name_of(t)} {f'({how}) ' if how else ''}"
                     f"at {where}: {t.next_step}")

    def do_thread(self, words: list[str]) -> None:
        self.who, self.call = self.threads_named(words)[0].who, 0
        self.number = self.who[0]
        self.show_place()

    def do_machine(self, words: list[str]) -> None:
        n = int(words[0])
        if not 0 <= n < len(self.world.machines):
            raise Refused(f"there is no machine {n}")
        self.number, self.who, self.call = n, (n, 0, 0), 0

    def show_place(self) -> None:
        t = self.thread
        if t.is_gone:
            self.say(f"{t} no longer exists")
            return
        calls = t.calls
        self.say(f"{t.name or t} at {calls[0] if calls else 'its beginning'}: {t.next_step}")
        self.show_source(0)

    def do_where(self, words: list[str]) -> None:
        for i, c in enumerate(self.threads_named(words)[0].calls):
            mark = "*" if i == self.call and not words else " "
            self.say(f"{mark}{i} {c}")

    def do_up(self, words: list[str]) -> None:
        self.choose_call(self.call + int(words[0] if words else 1))

    def do_down(self, words: list[str]) -> None:
        self.choose_call(self.call - int(words[0] if words else 1))

    def choose_call(self, n: int) -> None:
        calls = self.thread.calls
        if not 0 <= n < len(calls):
            raise Refused("no such call")
        self.call = n
        self.say(f"{n} {calls[n]}")
        self.show_source(0)

    def do_list(self, _: list[str]) -> None:
        if not self.show_source(5):
            raise Refused("no source for this line")

    def show_source(self, around: int) -> bool:
        calls = self.thread.calls
        c = calls[self.call] if self.call < len(calls) else None
        if c is None or c.line is None:
            return False
        name = c.class_name.split("$")[0].replace(".", "/") + ".java"
        text = self.machine.read_file(f"/app/{name}")
        if text is None and self.source:
            try:
                with open(f"{self.source}/{name}", "rb") as f:
                    text = f.read()
            except OSError:
                return False
        lines = text.decode(errors="replace").splitlines() if text else []
        for n in range(max(1, c.line - around), min(len(lines), c.line + around) + 1):
            self.say(f"{'>' if n == c.line else ' '}{n:5} {lines[n - 1]}")
        return bool(lines)

    def do_locals(self, _: list[str]) -> None:
        scope = self.scope
        call = scope.call
        names = {slot: name for name, slot in call.names_and_slots}
        for slot, value in enumerate(call.locals):
            found = scope.object_in(value)
            self.say(f"#{slot} {names.get(slot, '')} = {value}{'' if found is None else f'  or {found!r}'}")

    def do_print(self, words: list[str]) -> None:
        text = " ".join(words)
        value = self.scope.read(text)
        self.say(self.described(value))
        if value is None or isinstance(value, (bool, int, float, str)):
            is_local = bool(self.thread.calls) and text in self.scope.call.raw_locals
            if is_local or re.fullmatch(r"[\w$]+(\.[\w$]+)+", text) and self.has_static(text):
                self.asked.append(_export.Asked(self.who, self.call, text, not is_local, value))

    def has_static(self, name: str) -> bool:
        try:
            self.thread.process.static_field(name)
        except ValueError:
            return False
        return True

    def do_set(self, words: list[str]) -> None:
        what, equals, value = " ".join(words).partition("=")
        if not equals:
            raise Refused('specify assignment, e.g. `set Till.balance = 3` or `set name = "x"`')
        try:
            given = self.scope.evaluate_to_keep(value.strip())
            self.scope.assign(what.strip(), given)
            if (given is None or isinstance(given, (bool, int, float, str))) and self.has_static(what.strip()):
                self.says_on(self.who[:2], "change", what.strip(), given)
        except (ValueError, TypeError, OverflowError) as e:
            raise Refused(str(e)) from None
        self.said_after(what.strip())

    def said_after(self, what: str) -> None:
        self.say(self.described(self.scope.read(what)))

    def do_visibility(self, words: list[str]) -> None:
        v = self.scope.views(" ".join(words))
        rows = [("in memory", repr(v.in_memory), "")]
        for t in v.threads:
            may = " or ".join(map(repr, t.may_load)) or "nothing yet"
            own = ", ".join("not known yet" if o is None else repr(o) for o in t.pending_stores)
            rows.append((str(t.thread.name or t.thread), may, f"on its way: {own}" if own else ""))
        widths = [max(len(r[i]) for r in rows) for i in (0, 1)]
        self.say(f"{'volatile ' if v.is_volatile else ''}{v.name}")
        for a, b, c in rows:
            self.say(f"  {a:{widths[0]}}  {b:{widths[1]}}  {c}".rstrip())

    def do_gcroot(self, words: list[str]) -> None:
        what = self.scope.read(" ".join(words))
        if not isinstance(what, Object):
            raise Refused(f"{' '.join(words)} is not an object")
        for line in what._process.gc_root_path(what) or ["none: the object can be collected"]:
            self.say(f"  {line}")

    @staticmethod
    def described(value: object) -> str:
        if isinstance(value, Array):
            some = value[:20]
            return f"{value!r} of {len(value)}: {some}{' ...' if len(value) > 20 else ''}"
        if isinstance(value, Object):
            return "\n".join([repr(value), *(f"  {k} = {v!r}" for k, v in fields(value).items())])
        return repr(value)

    # What changed, and who changed it

    def do_changes(self, words: list[str]) -> None:
        # `all` after a name, or alone if no moment is kept under that word.
        is_all = words[-1:] == ["all"] and (len(words) == 2 or "all" not in self.kept)
        words = words[:-1] if is_all else words
        for row in self.changes(words[0] if words else None, is_all)["rows"]:
            # The tags are in it.
            self.out(row["text"])

    def earlier(self, name: Optional[str] = None) -> Optional[World]:
        """The world before the last command that changed it, or as it was kept under a name. None: nothing was done yet."""
        if name is not None:
            if name not in self.kept:
                raise Refused(f"no snapshot named {name}{near(name, self.kept)}")
            return self.kept[name][0][0]
        return self.undo[-1][0] if self.undo else None

    def changes(self, name: Optional[str] = None, all: bool = False) -> dict:
        """What differs from the earlier world, as `rows` for a list: each has its `text` and its `kind`, which is `head`,
        `memory`, `object`, `thread`, `monitor`, `file`, `socket`, `console` or `more`. A row of memory or of an object says where it is: `machine`,
        `process` and `address`. `back` says that the earlier world is the later of the two: the session went back.
        Without `all`, the values and objects that are the JDK's own (`is_the_jdks`) are counted in a row, not listed."""
        before = self.earlier(name)
        if before is None:
            return {"rows": [{"text": "no command has changed anything yet", "kind": "more"}], "back": False}
        steps = self.steps() - steps_in(before.script())
        back = steps < 0
        found = before.changes_since(self.world) if back else self.world.changes_since(before)
        rows: list[dict] = []

        def part(heading: str, some: list[dict], rest: int = 0, of: str = "") -> None:
            shown = [row for row in some if all or not row.pop("jdk", False)]
            if some:
                rows.append({"text": heading, "kind": "head"})
                rows.extend(shown[:MAX_CHANGES])
            if shown and (more := len(shown) - MAX_CHANGES + rest) > 0:
                rows.append({"text": f"  ... and {more} more {of}", "kind": "more"})
            if hidden := len(some) - len(shown):
                rows.append({"text": f"  and {hidden} in the JDK's own classes: `changes all` lists them, or J on the screen", "kind": "more"})

        notes = self.notes if found["cells"] or found["created"] and not back else None
        memory = [self.cell_row(c, back, notes) for c in found["cells"]]
        part("MEMORY", memory, found["cells_in_all"] - len(memory), "values")
        made = [] if back else [self.object_row(o, notes) for o in found["created"]]
        part("OBJECTS", made, found["created_in_all"] - len(made), "objects")
        if back and found["created_in_all"]:
            rows += [{"text": "OBJECTS", "kind": "head"}, {"text": f"  {found['created_in_all']} are not created yet", "kind": "more"}]
        later = before if back else self.world
        part("THREADS", [self.thread_row(Thread(later, tuple(who)), moved, back) for who, moved in found["threads"]])
        # These read the same in both directions: what is so now, and what it was.
        now = self.world.changes_since(before) if back else found
        monitors = [{"text": self.named(f"  {c['shown']}", (c["machine"], c["process"])), "kind": "monitor", "jdk": is_jdk_class(c["name"]) and not c["name"].startswith("java.lang.Object@")}
                    for c in now["monitors"]]
        part("MONITORS", monitors, of="monitors")
        part("FILES", [{"text": f"  {c['machine']}:{c['shown']}", "kind": "file"} for c in now["files"]], of="files")
        part("SOCKETS", [{"text": f"  {c['shown']}", "kind": "socket"} for c in now["sockets"]], of="sockets")
        said = [(m, line) for m, text in ([] if back else found["console"]) for line in text.splitlines()]
        part("CONSOLE", [{"text": f"  {m}| {line}", "kind": "console"} for m, line in said], of="lines")
        if not rows:
            rows.append({"text": "nothing changed", "kind": "more"})
        return {"rows": rows, "back": back, "steps": abs(steps)}

    def cell_row(self, c: dict, back: bool, notes) -> dict:
        """A value in memory that changed: what it is, what it was, and who stored it if that was observed."""
        value, was = (c["before_shown"], c["after_shown"]) if back else (c["after_shown"], c["before_shown"])
        of = tuple(c["of"])
        by = notes.origin(*of, c["at"], False)
        text = self.named(f"  {c['name']} = {value} (was {was}){f'  by {by[2]}' if by else ''}", of)
        jdk = is_the_jdks(c["name"], by[2] if by else None)
        return {"text": text, "kind": "memory", "machine": of[0], "process": of[1], "address": c["at"], "jdk": jdk}

    def object_row(self, o: dict, notes) -> dict:
        of = tuple(o["of"])
        by = notes.origin(*of, o["at"], True)
        text = self.named(f"  new {o['name']}{f'  by {by[2]}' if by else ''}", of)
        jdk = is_the_jdks(o["name"], by[2] if by else None, made=True)
        return {"text": text, "kind": "object", "machine": of[0], "process": of[1], "address": o["at"], "jdk": jdk}

    @staticmethod
    def thread_row(t: Thread, moved: object, back: bool) -> dict:
        if isinstance(moved, dict):
            a, b = (place or "its beginning" for place in (reversed(moved["Went"]) if back else moved["Went"]))
            what = f"went on in {b}" if a == b else f"{a} -> {b}"
        else:
            what = {("Began", False): "began", ("Ended", False): "ended", ("Began", True): "not started yet",
                    ("Ended", True): "not returned yet"}[str(moved), back]
        return {"text": f"  {'/'.join(map(str, t.who))} {name_of(t)}: {what}", "kind": "thread"}

    def origin_said(self, of: tuple[int, int], at: int, made: bool = False) -> str:
        """Who stored last to the value at an address, or who made the object there; or why that is not known."""
        found = self.notes.origin(*of, at, made)
        if found:
            return f"{'made' if made else 'stored'} by {found[2]}"
        if not self.observes:
            return "not recorded: `trace on` records from now on"
        return "allocated before tracing began" if made else "not written since tracing began"

    def do_last_write(self, words: list[str]) -> None:
        text = " ".join(words)
        at = self.scope.address(text)
        value = self.scope.read(text)
        self.say(f"{text} = {value!r}: {self.origin_said(self.thread.process._id, at)}")

    def do_traffic(self, words: list[str]) -> None:
        if words and not all(w.isdigit() for w in words[:2]):
            raise Refused("traffic [PORT [COUNT]]: recent socket reads and writes, optionally filtered by port and count")
        port, count = (int(words[0]) if words else None), (int(words[1]) if words[1:] else 20)
        found = determino.World._traffic(self.notes, port)
        if not found:
            self.say("no bytes read from or written to a connection" + (f" of port {port}" if port else "")
                     + ("" if self.observes else "; tracing is off: `trace on`"))
        for t in found[-count:]:
            self.say(str(t))

    def do_access_log(self, words: list[str]) -> None:
        count = int(words.pop()) if words[1:] and words[-1].isdigit() else 20
        if not words:
            raise Refused("access-log [KIND] FIELD [COUNT]: loads and stores of a field so far, such as `access-log Till.balance`")
        found = self.world.access_log(" ".join(words))
        if not found:
            self.say(f"no accesses to {words[-1]}")
        if len(found) > count:
            self.say(f"the last {count} of {len(found)}:")
        for entry in found[-count:]:
            self.say(str(entry))

    def do_unpaired_calls(self, words: list[str]) -> None:
        if len(words) != 2:
            raise Refused("unpaired-calls ACQUIRE RELEASE: two methods that belong together, such as shop.Pool.borrow shop.Pool.giveBack")
        for entry in self.world.unpaired_calls(*words) or ["no unpaired calls"]:
            self.say(str(entry))

    def do_unsynced_outputs(self, words: list[str]) -> None:
        for entry in self.world.unsynced_outputs() or ["no unsynced output"]:
            self.say(str(entry))

    def do_missed_notifications(self, words: list[str]) -> None:
        if words not in ([], ["all"]):
            raise Refused("missed-notifications, missed-notifications all: threads that wait for an earlier notification; all: also inside the JDK")
        for entry in self.world.missed_notifications(include_jdk=bool(words)) or ["no missed notifications"]:
            self.say(str(entry))

    def do_lock_order_inversions(self, words: list[str]) -> None:
        if words not in ([], ["all"]):
            raise Refused("lock-order-inversions, lock-order-inversions all: locks that threads acquire in different orders; all: also under a common lock")
        for entry in self.world.lock_order_inversions(include_guarded=bool(words)) or ["no lock order inversions"]:
            self.say(str(entry))

    def do_leaked_files(self, words: list[str]) -> None:
        if words not in ([], ["all"]):
            raise Refused("leaked-files, leaked-files all: files and sockets that the program can no longer close, or all that are open")
        is_all = bool(words)
        for entry in self.world.leaked_files(include_reachable=is_all, include_jdk=is_all) or ["no leaked files"]:
            self.say(str(entry))

    def do_stale_loads(self, words: list[str]) -> None:
        if words:
            raise Refused("stale-loads: loads so far that returned an older value than another thread had stored")
        for entry in self.world.stale_loads() or ["no stale loads"]:
            self.say(str(entry))

    def do_timeline(self, words: list[str]) -> None:
        self.say(str(self.world.timeline(int(words[0]) if words else 80)))

    def do_accesses(self, words: list[str]) -> None:
        points = self.checked(self.points_in(words))
        if not points:
            raise Refused("accesses POINT...: loads, stores, and locks by the current thread up to POINT")
        found = self.thread.accesses(*points)
        self.say(f"{found.steps} steps" + ("" if found.reached else ", and the point was not reached"))
        for t in found.places[:TOUCHES]:
            self.say(f"{t.name}: {t}")
        if len(found.places) > TOUCHES:
            self.say(f"... and {len(found.places) - TOUCHES} more places")

    def do_conflicts(self, words: list[str]) -> None:
        if len(words) < 2:
            raise Refused("conflicts THREAD POINT...: conflicting memory accesses and shared locks between the current thread and THREAD up to POINT")
        other, points = self.threads_named(words[:1])[0], self.checked(self.points_in(words[1:]))
        mine, theirs = self.thread.accesses(*points), other.accesses(*points)
        for found, t in ((mine, self.thread), (theirs, other)):
            if not found.reached:
                self.say(f"{name_of(t) or t._step_id} did not reach the point when run alone; {found.steps} steps executed")
        shared = mine.conflicts_with(theirs)
        for s in shared:
            self.say(str(s))
        if not shared:
            self.say("no conflicting memory accesses or shared monitors")

    def object_named(self, text: str) -> Object:
        value = self.scope.read(text)
        if not isinstance(value, Object):
            raise Refused(f"{text} is {value!r}, which has no address: only objects and arrays have one")
        return value

    def do_allocation_site(self, words: list[str]) -> None:
        found = self.object_named(" ".join(words))
        self.say(f"{found!r}: {self.origin_said(found._process._id, address(found), True)}")

    def do_references(self, words: list[str]) -> None:
        if not words:
            raise Refused("references WHAT: fields and array elements referencing the object")
        found = self.object_named(" ".join(words))
        places = found._process.references_to(found, 101)
        self.say("\n".join(places[:100] + ["and more"] * (len(places) > 100))
                 or f"no field and no element refers to {found!r}; local variables are not searched")

    def do_trace(self, words: list[str]) -> None:
        if words in (["on"], ["off"]):
            if self.observes != (words == ["on"]):
                self.observes, self.replays = not self.observes, False
                self.world.observe(self.observes)
        elif words:
            raise Refused("specify `trace on` or `trace off`")
        self.say(f"tracing is {'on' if self.observes else 'off'}")

    def do_tag(self, words: list[str]) -> None:
        if len(words) == 1:
            raise Refused("specify object and tag name, e.g. `tag till first` (`tag` alone lists tags)")
        if words:
            found = self.object_named(" ".join(words[:-1]))
            of = found._process._id
            self.tags = {k: v for k, v in self.tags.items() if v[0] != words[-1]}
            self.tags[(*of, address(found))] = (words[-1], self.identity(of, address(found)))
            return self.say(repr(found))
        for (m, p, at), (name, identity) in self.tags.items():
            still = self.identity((m, p), at) == identity
            self.out(f"{name}: {identity[0]}@{at}{'' if still else ' (not there now)'}")
        if not self.tags:
            self.say("no tags: `tag WHAT NAME` gives an object a name")

    def do_untag(self, words: list[str]) -> None:
        if len(words) != 1 or words[0] not in {name for name, _ in self.tags.values()}:
            raise Refused(f"specify tag name to remove; there {'are ' + ', '.join(name for name, _ in self.tags.values()) if self.tags else 'are none'}")
        self.tags = {k: v for k, v in self.tags.items() if v[0] != words[0]}

    def identity(self, of: tuple[int, int], at: int, notes=None) -> tuple:
        """What tells an object from another that is at the same address at another time: its class, and the step that made
        it if that is known."""
        found = self.world._native.thing(of, at)
        made = (notes or self.notes).origin(*of, at, True)
        return (found[1] if found else None, made[1] if made else None)

    def named(self, text: str, of: Optional[tuple[int, int]] = None) -> str:
        """The text with the tag of each object in it after the object's address: `shop.Till@449696 (first)`. The addresses
        are those of the current thread's process, or of the one given."""
        if not self.tags:
            return text
        of = of or self.who[:2]
        shown = {int(at) for at in re.findall(r"@(\d+)\b", text)}
        asked = [(at, name, identity) for (m, p, at), (name, identity) in self.tags.items() if (m, p) == of and at in shown]
        notes = self.notes if asked else None
        names = {at: name for at, name, identity in asked if self.identity(of, at, notes) == identity}
        return re.sub(r"@(\d+)\b", lambda m: f"{m[0]} ({names[int(m[1])]})" if int(m[1]) in names else m[0], text) if names else text

    def do_info(self, words: list[str]) -> None:
        for what in words[:1] or determino.COMPONENTS:
            text = self.machine.look(what)
            lines = [line for line in text.splitlines() if not words[1:] or words[1] in line]
            if not words:
                # Of the big ones only how big they are.
                self.say(f"-- {what}: {len(lines)} lines")
                lines = lines if len(lines) <= 12 else []
            for line in lines[:200]:
                self.say(line)
            if len(lines) > 200:
                self.say(f"... and {len(lines) - 200} more lines; narrow your search")

    def do_stop_reason(self, _: list[str]) -> None:
        self.say(str(self.world.stop_reason()))

    def rest_said(self) -> str:
        """Why nothing goes on, in a line and one for each thread that waits; nothing if the program is over or a thread
        can go, which only a held one can after a run."""
        rest = self.world.stop_reason()
        played = self.world._native.is_scripted
        if rest.kind in ("goes", "over") or all(played(t.who[:2]) for t in self.world.threads):
            # A process that the script plays waits for as long as the script lets it: the programs are over.
            return ""
        return str(rest)

    def steps(self) -> int:
        """How many steps were done from the beginning to this moment."""
        return steps_in(self.world.script())

    def do_state(self, words: list[str]) -> None:
        path, depth = (words[0] if words else ""), int(words[1]) if words[1:] else 1
        shown = list(_state.lines(self.world.state(path, depth)))
        for line in shown[:400]:
            self.say(line)
        if len(shown) > 400:
            self.say(f"... and {len(shown) - 400} more lines; specify a deeper path")

    def do_stepi(self, words: list[str]) -> None:
        n = int(words[0]) if words else 1
        self.thread.step(n)
        self.how = [_export.Steps(self.who, n)]
        self.show_place()

    def do_next(self, words: list[str], how: str = "over") -> None:
        t, self.how, times = self.thread, [], 1
        if words and words[0].isdigit():
            times, words = int(words[0]), words[1:]
        if words not in ([], ["all"]):
            raise Refused(f"unexpected {words[0]!r}: a count and `all` can follow")
        every = words == ["all"]
        while self.goes_by_a_line(t, how, every) and (times := times - 1) > 0 and not t.is_gone:
            pass
        self.show_place()

    def goes_by_a_line(self, t: Thread, how: str, every: bool) -> bool:
        """One `next`, `step` or `finish`. False: it didn't get there."""
        hold = self.all_held if every else []
        ended = t.step_out(all=every, hold=hold) if how == "out" else t.next_line(how == "into", all=every, hold=hold)
        if not ended and not t.is_gone:
            why = self.rest_said().split("\n")[0] if ended.reason in ("idle", "blocked") else ""
            self.say(f"did not {'return' if how == 'out' else 'reach another line'}: {why or ended.reason}; `steps` lists available steps, and `next all` permits them")
        self.call = 0
        c = None if t.is_gone or not t.calls else t.calls[0]
        to = None if c is None or c.bytecode is None or not ended else Point("instruction", f"{c.class_name}.{c.method}", c.bytecode)
        self.how.append(_export.NextLine(t.who, how, tuple(self.held_now) if every else None, to))
        return bool(ended)

    @property
    def held_now(self) -> list[tuple[int, int, int] | str]:
        return [*sorted(self.held), *sorted(self.held_parts)]

    def do_step(self, words: list[str]) -> None:
        self.do_next(words, "into")

    def do_finish(self, words: list[str]) -> None:
        self.do_next(words, "out")

    def do_until(self, words: list[str]) -> None:
        points = self.checked(self.points_in(words))
        self.thread.until(*points)
        self.how = [_export.Until(self.who, tuple(map(as_point, points)))]
        self.call = 0
        self.show_place()

    @staticmethod
    def points_in(words: list[str]) -> list[str]:
        """`store A.x load A.y` are two points."""
        found: list[str] = []
        kind = ""
        for word in words:
            if kind == "from " and found:
                # `A.b from C.d`: the method, when that one called it.
                found[-1] += f" from {word}"
                kind = ""
            elif kind in ("throws ", "blocks ") and word in POINT_WORDS:
                # `throws` alone, of any exception, and then another point.
                found.append(kind.strip())
                kind = f"{word} "
            elif not kind and word == "blocked":
                found.append(word)
            elif not kind and word == "on" and found[-1:] == ["blocked"]:
                kind = f"{found.pop()} on "
            elif not kind and word.startswith(("/", "C:")) and found[-1:] == ["changes file"]:
                found[-1] += f" {word}"
            elif not kind and word.isdigit() and found[-1:] in (["reads socket"], ["writes socket"]):
                # Of the connections of this port.
                found[-1] += f" {word}"
            elif "." in word or ":" in word or kind:
                found.append(f"{kind}{word}")
                kind = ""
            else:
                kind += f"{word} "
        if kind in ("throws ", "blocks "):
            found.append(kind.strip())
        elif kind:
            raise Refused(f"{kind.strip()} what?")
        return found

    def checked(self, points: list[str]) -> list[str]:
        """The same points. Refused if one names a class, a field or a method that is not there."""
        process = self.thread.process
        try:
            for p in points:
                self.names.check(process, as_point(p))
        finally:
            self.say_notes()
        return points

    def say_notes(self) -> None:
        for note in self.names.notes:
            self.say(note)
        self.names.notes.clear()

    def do_continue(self, words: list[str]) -> None:
        self.run(self.checked(self.points_in(words)), self.points)

    def do_chaos(self, words: list[str]) -> None:
        if len(words) != 1 or words[0] != "off" and not words[0].isdigit():
            raise ValueError("specify chaos seed (integer) or `off`")
        self.world.policy = "" if words[0] == "off" else f"chaos={words[0]}"

    def do_policy(self, words: list[str]) -> None:
        if words:
            self.world.policy = "" if words == ["default"] else " ".join(words)
        self.say(f"policy: {str(self.world.policy) or 'default'}")

    def do_profile(self, words: list[str]) -> None:
        with self.world.profile() as p:
            self.do_continue(words)
        self.say(str(p))

    def run(self, until: list, breakpoints: list = []) -> None:
        """Until a thread is at one of these points, or at a breakpoint whose condition holds."""
        t = self.thread
        # Those that stand at a point and were told of, each with where: it counts again once the thread has left.
        waits: list[tuple[Thread, Optional[tuple]]] = []
        how: list[_export.How] = []
        throws = self.caught()
        points = [*until, *breakpoints]
        if (points or throws) and t.who not in self.held and not t.is_gone and t.is_at(*points, *throws):
            # It was stopped here before.
            can_go = t.can_go
            if not leaves(t, [*points, *throws]):
                waits.append((t, position(t)))
            if can_go:
                how.append(_export.Steps(t.who, 1))
        is_plain, steps = not waits, 0
        while True:
            ended = self.world._run_to(points_by_thread([*points, *throws]), self.all_held, max_steps=MAX_STEPS - steps, past=[w for w, _ in waits])
            steps += ended.steps
            at = ended.thread
            if not at or at.is_at(*until, *throws) or self.stops_at(at, breakpoints, self.say):
                break
            # A breakpoint that doesn't stop it. Who stands at one is passed over until it has left.
            is_plain = False
            waits = [(w, place) for w, place in waits if not w.is_gone and position(w) == place]
            before = self.world._native.steps_done()
            if not leaves(at, [*points, *throws]):
                waits.append((at, position(at)))
            steps += self.world._native.steps_done() - before
        if is_plain and ended.reason != "limit" and not throws:
            found = ended.thread.who if ended.thread else None
            self.how = [*how, _export.Go(tuple(map(as_point, points)), tuple(self.held_now), str(self.world.policy), found)]
        if ended.thread:
            self.who, self.number, self.call = ended.thread.who, ended.thread.who[0], 0
            self.say(f"after {steps} steps")
            self.show_place()
            if ended.point in throws:
                thrown = ended.thread.process.object_at(self.world._native.throws(ended.thread.who)[0])
                self.say(f"about to throw {determino.class_name(thrown)}")
        elif ended.reason == "limit":
            self.say(f"still running after {steps} steps; run `continue` again to continue, or `threads` to inspect threads")
            self.say_diagnostics(ended)
        elif ended.reason == "scripted":
            self.say(f"after {steps} steps, {ended.woken} woke up with no script attached")
        else:
            held = f"; held: {', '.join(map(str, self.all_held))}" if self.all_held else ""
            self.say(f"after {steps} steps, no more steps possible{held}")
            self.say_diagnostics(ended)
            if why := self.rest_said():
                self.say(why)
            for m in self.world.machines:
                if m.processes and m.status is not None:
                    self.say(f"machine {m.number}: the program exited with {m.status}")

    def say_diagnostics(self, ended: determino.Ended) -> None:
        for d in ended.diagnostics:
            self.say(f"why: {d}")

    def stops_at(self, t: Thread, points: list[Point], says: Callable[[str], None] = lambda _: None) -> Optional[Point]:
        """The first of these breakpoints that stops the thread where it stands. One with a message gives that to `says` instead."""
        found = None
        for p in points:
            if not t.is_at(p) or p in self.conditions and not holds(self.conditions[p], t, says):
                continue
            if p in self.logs:
                says(message(self.logs[p], t))
            else:
                found = found or p
        return found

    def caught(self) -> list[Point]:
        """Where the exceptions that `catch` named are thrown."""
        return [Point("throws", c) if c else Point("throws") for c in self.catches]

    def past_points(self, words: list[str]) -> tuple[list[Point], list[Point]]:
        """Where to go in what was done: the points in these words; or the breakpoints, and then also as those whose
        conditions count. One with a message stops nothing."""
        if points := [as_point(p) for p in self.checked(self.points_in(words))]:
            return points, []
        breakpoints = [p for p in self.points if p not in self.logs]
        return breakpoints, breakpoints

    def do_reverse_continue(self, words: list[str]) -> None:
        points, breakpoints = self.past_points(words)
        if not points:
            raise Refused("missing target: specify a point or a breakpoint")
        before = self.world._native.steps_done()
        while (at := self.world.reverse_continue(*points)) and breakpoints and not self.stops_at(at, breakpoints):
            pass
        if at is None:
            self.world.replay_steps(before - self.world._native.steps_done())
            raise Refused("no thread has reached that point")
        self.who, self.number, self.call = at.who, at.who[0], 0
        self.show_place()

    def do_reverse_next(self, words: list[str]) -> None:
        for _ in range(int(words[0]) if words else 1):
            self.thread.reverse_next_line()
        self.call = 0
        self.show_place()

    def do_reverse_step(self, words: list[str]) -> None:
        for _ in range(int(words[0]) if words else 1):
            self.thread.reverse_step_into()
        self.call = 0
        self.show_place()

    def do_reverse_finish(self, words: list[str]) -> None:
        for _ in range(int(words[0]) if words else 1):
            self.thread.reverse_step_out()
        self.call = 0
        self.show_place()

    def do_reverse_stepi(self, words: list[str]) -> None:
        for _ in range(int(words[0]) if words else 1):
            self.thread.reverse_step()
        self.call = 0
        self.show_place()

    def do_replay_continue(self, words: list[str]) -> None:
        points, breakpoints = self.past_points(words)
        at = self.world.replay_continue(*points) if points else None
        while at and breakpoints and not self.stops_at(at, breakpoints):
            at = self.world.replay_continue(*points)
        if at is not None:
            self.who, self.number, self.call = at.who, at.who[0], 0
        elif points:
            self.say("no thread reaches that point before the end of recorded history")
        else:
            self.world.replay_steps(sys.maxsize)
        self.show_place()

    def replay(self, forward: Callable[[Thread], object], words: list[str]) -> None:
        for _ in range(int(words[0]) if words else 1):
            forward(self.thread)
        self.call = 0
        self.show_place()

    def do_replay_next(self, words: list[str]) -> None:
        self.replay(Thread.replay_next_line, words)

    def do_replay_stepi(self, words: list[str]) -> None:
        self.replay(Thread.replay_step, words)

    def do_replay_finish(self, words: list[str]) -> None:
        self.replay(Thread.replay_step_out, words)

    def do_until_thread(self, words: list[str]) -> None:
        self.run([determino.begins(" ".join(words))])

    def do_break(self, words: list[str]) -> None:
        # `break POINT if CONDITION log MESSAGE`, as typed: a condition can have quotes.
        typed_words = self.last[len(self.last.split()[0]):]
        m = re.fullmatch(r"(.*?)(?:\s+if\s+(.+?))?(?:\s+log\s+(.+))?", typed_words)
        condition, log = m[2], m[3]
        points = [as_point(p) for p in self.checked(self.points_in(words_of(m[1])))]
        if (condition or log) and not points:
            raise Refused("missing breakpoint: `break POINT if CONDITION`, `break POINT log MESSAGE`")
        for p in points:
            if p not in self.points:
                self.points.append(p)
            for given, kept in (condition, self.conditions), (log, self.logs):
                kept.pop(p, None)
                if given:
                    kept[p] = given
        self.show_points()

    def shown(self, p: Point) -> str:
        """A breakpoint as `break` takes it."""
        return typed(p) + (f" if {self.conditions[p]}" if p in self.conditions else "") + (f" log {self.logs[p]}" if p in self.logs else "")

    def show_points(self) -> None:
        for i, p in enumerate(self.points):
            self.say(f"{i} {self.shown(p)}")
        for c in self.catches:
            self.say(f"catch {c or 'any exception'}")
        if not (self.points or self.catches):
            self.say("no breakpoints")

    def do_watch(self, words: list[str]) -> None:
        kinds = ("store", "swap")
        if words[:1] == ["changes"] and len(words) == 2:
            kinds, words = ("changes",), words[1:]
        if len(words) != 1 or "." not in words[0]:
            raise Refused("specify field to watch, e.g. `watch Till.balance` or `watch changes Till.balance`")
        self.checked([f"{kind} {words[0]}" for kind in kinds])
        self.points += [p for kind in kinds if (p := as_point(f"{kind} {words[0]}")) not in self.points]
        self.show_points()

    def do_catch(self, words: list[str]) -> None:
        if words == ["off"]:
            self.catches = []
        elif words[:1] and not words[1:]:
            self.names.check_named(self.thread.process, words[0])
            self.say_notes()
            self.catches = [c for c in self.catches if c != words[0]] + [words[0]]
        elif not words:
            self.catches = [""]
        else:
            raise Refused("catch what? Specify an exception class, nothing for any, or `off`")
        self.show_points()

    def do_delete(self, words: list[str]) -> None:
        p = self.points.pop(int(words[0]))
        self.conditions.pop(p, None)
        self.logs.pop(p, None)

    def do_suspend(self, words: list[str]) -> None:
        # `pool-*` is every thread with such a name, including those that start later.
        parts = [w for w in words if w in PARTS or is_pattern(w)]
        threads = [w for w in words if w not in parts]
        if threads or not words:
            self.held.update(t.who for t in self.threads_named(threads))
        self.held_parts.update(parts)
        self.say(f"held: {', '.join(map(str, self.all_held))}")

    def do_resume(self, words: list[str]) -> None:
        threads = [w for w in words if w not in PARTS and not is_pattern(w)]
        if threads or not words:
            self.held.difference_update(t.who for t in self.threads_named(threads))
        self.held_parts.difference_update(words)

    def do_steps(self, _: list[str]) -> None:
        for step in self.world.possible_steps():
            self.say(f"{step:16} {self.world.describe(step)}")

    def do_execute(self, words: list[str]) -> None:
        self.world.step(" ".join(words))
        self.show_place()

    def do_drain(self, words: list[str]) -> None:
        for t in self.threads_named(words):
            who = "/".join(map(str, t.who))
            own = re.compile(rf"(drain|late) {who}(/|$)")
            n = 0
            while step := next(filter(own.match, self.world.possible_steps()), None):
                self.world.step(step)
                n += 1
            self.say(f"{t.name or who}: {n} steps")

    def do_flush(self, _: list[str]) -> None:
        self.machine.flush_stores()
        self.says_on(self.number, "flush_stores")

    def do_fail(self, words: list[str]) -> None:
        self.thread.fail(*words[:1])
        self.says_on(self.who, "fail", *words[:1])
        self.show_place()

    def says_on(self, what: tuple | int, method: str, *arguments: object, **named: object) -> None:
        """What was done was this method, of a thread, a process or a machine."""
        self.how = [_export.On(what, method, arguments, tuple(named.items()))]

    def do_stdin(self, words: list[str]) -> None:
        text = " ".join(words) + "\n"
        self.machine.send_input(text)
        self.says_on(self.number, "send_input", text)

    # What comes from outside

    def do_tick(self, words: list[str]) -> None:
        self.machine.advance_time(float(words[0]))
        self.says_on(self.number, "advance_time", float(words[0]))

    def do_skew_clock(self, words: list[str]) -> None:
        self.machine.shift_clock(float(words[0]))
        self.says_on(self.number, "shift_clock", float(words[0]))

    def do_power_cycle(self, _: list[str]) -> None:
        self.machine.fail_power()
        self.says_on(self.number, "fail_power")
        self.who, self.call = (self.number, 0, 0), 0
        self.show_place()

    def do_disk_space(self, words: list[str]) -> None:
        pages = None if words[0] == "all" else int(words[0])
        self.machine.limit_disk_space(pages)
        self.says_on(self.number, "limit_disk_space", pages)

    def do_disk_latency(self, words: list[str]) -> None:
        self.machine.set_disk_latency(float(words[0]))
        self.says_on(self.number, "set_disk_latency", float(words[0]))

    def do_disk_bandwidth(self, words: list[str]) -> None:
        limit = None if words[0] == "all" else int(words[0])
        self.machine.limit_disk_bandwidth(limit)
        self.says_on(self.number, "limit_disk_bandwidth", limit)

    def do_delay(self, words: list[str]) -> None:
        self.thread.delay(float(words[0]))
        self.says_on(self.who, "delay", float(words[0]))

    def do_open_files(self, words: list[str]) -> None:
        count = None if words[0] == "default" else int(words[0])
        self.machine.limit_open_files(count)
        self.says_on(self.number, "limit_open_files", count)

    def do_native_memory(self, words: list[str]) -> None:
        known = {"stop", "report", "reuse", "uninitialized"}
        if not words or not known.issuperset(words) or {"stop", "report"}.issubset(words):
            raise Refused("native-memory stop|report [reuse] [uninitialized]")
        options = {"on_error": "report" if "report" in words else "stop"}
        chosen = {"reuse_addresses": "reuse" in words, "uninitialized_reads": "uninitialized" in words}
        options.update({name: True for name, on in chosen.items() if on})
        self.machine.check_native_memory(**options)
        self.says_on(self.number, "check_native_memory", **options)

    def other_machine(self, words: list[str]) -> determino.Machine:
        n = int(words[0])
        if not 0 <= n < len(self.world.machines) or n == self.number:
            raise Refused(f"there is no other machine {n}")
        return self.world.machines[n]

    def do_disconnect(self, words: list[str]) -> None:
        self.world.disconnect(self.machine, self.other_machine(words))
        self.says_on(self.number, "disconnect", _export.OtherMachine(int(words[0])))

    def do_reconnect(self, words: list[str]) -> None:
        self.world.reconnect(self.machine, self.other_machine(words))
        self.says_on(self.number, "reconnect", _export.OtherMachine(int(words[0])))

    def process_named(self, words: list[str]) -> determino.Process:
        n = int(words[0]) if words else self.who[1]
        found = next((p for p in self.machine.processes if p.number == n), None)
        if found is None:
            raise Refused(f"there is no process {n}")
        return found

    def do_kill(self, words: list[str]) -> None:
        p = self.process_named(words)
        p.kill()
        self.says_on((self.number, p.number), "kill")

    def do_term(self, words: list[str]) -> None:
        p = self.process_named(words)
        p.terminate()
        self.says_on((self.number, p.number), "terminate")

    def faults(self) -> list[dict]:
        """The faults that can be done now, in the order of the list that `faults` prints: each with its `number` there,
        from 1, the `part` of the world that it is one of, its `step`, and `about`, which says what the step does."""
        return [{"number": n, "part": f.part, "step": f.step, "about": f.description.removeprefix(f.step).strip()}
                for n, f in enumerate(self.world.faults(), 1)]

    def do_faults(self, words: list[str]) -> None:
        found = self.faults()
        if words:
            return self.bring_about(" ".join(words), found)
        width = max((len(f["step"]) for f in found), default=0)
        for part in FAULT_PARTS:
            some = [f for f in found if f["part"] == part]
            if some:
                self.say(part.upper())
            for f in some:
                self.say(f"  {f['number']:>{len(str(len(found)))}}  {f['step']:<{width}}  {f['about']}".rstrip())
        if not found:
            self.say("no fault can be injected now")

    def bring_about(self, wanted: str, found: list[dict]) -> None:
        """Does one fault of the list: the one with this number, or with this step."""
        if wanted.isdigit():
            if not 0 < int(wanted) <= len(found):
                raise Refused(f"unknown fault {wanted}; `faults` lists {len(found)} available")
            fault = found[int(wanted) - 1]
        else:
            # An unknown step is refused here, with what is wrong with it.
            about = self.world.describe(wanted)
            fault = next((f for f in found if f["step"] == wanted), None)
            if fault is None:
                raise Refused(f"cannot inject fault now: {about}; `faults` lists available faults, and `execute STEP` executes any step")
        self.world.step(fault["step"])
        self.say(f"did: {fault['step']} {fault['about']}".rstrip())
        self.look_at_one_left()

    def look_at_one_left(self) -> None:
        """If the current thread is gone, one that is left becomes the current one: of its machine, if there is one."""
        if self.thread.is_gone:
            left = sorted(self.world.threads, key=lambda t: t.who[0] != self.number)
            if left:
                self.who, self.number, self.call = left[0].who, left[0].who[0], 0

    def do_latency(self, words: list[str]) -> None:
        if len(words) != 2:
            raise Refused("specify target machine and latency in seconds (e.g. `latency 1 0.05` for 50 ms each way)")
        other = self.other_machine(words)
        seconds = float(words[1])
        self.world.set_latency(self.machine, other, seconds)
        self.says_on(self.number, "set_latency", _export.OtherMachine(other.number), seconds)

    def do_bandwidth(self, words: list[str]) -> None:
        if len(words) != 2:
            raise Refused("specify target machine and bytes per second (e.g. `bandwidth 1 125000`; `bandwidth 1 none` removes the limit)")
        other = self.other_machine(words)
        rate = None if words[1] == "none" else int(words[1])
        self.world.set_bandwidth(self.machine, other, rate)
        self.says_on(self.number, "set_bandwidth", _export.OtherMachine(other.number), rate)

    def do_partition(self, words: list[str]) -> None:
        count = len(self.world.machines)
        if not words:
            raise Refused("specify partition groups as machine lists, e.g. `partition 0,1 2`")
        for word in words:
            if not re.fullmatch(r"\d+(,\d+)*", word):
                raise Refused(f"{word} is not a valid machine list; expected comma-separated numbers, e.g. `0,1`")
        groups = [[int(n) for n in word.split(",")] for word in words]
        named = [n for group in groups for n in group]
        if absent := [n for n in named if n >= count]:
            raise Refused(f"unknown machine {absent[0]}; valid machines are 0 to {count - 1}")
        if twice := [n for n in named if named.count(n) > 1]:
            raise Refused(f"machine {twice[0]} appears in multiple partitions")
        steps = self.world._native.partition(groups)
        if not steps:
            raise Refused("there is only one machine" if count == 1 else "no link to cut: these groups are already partitioned")
        for step in steps:
            self.world.step(step)
        self.say(f"cut {len(steps)} links: {', '.join(s.removeprefix('cut ') for s in steps)}")

    def do_heal(self, _: list[str]) -> None:
        steps = self.world._native.heal()
        if not steps:
            raise Refused("no link is cut")
        for step in steps:
            self.world.step(step)
        self.say(f"mended {len(steps)} links: {', '.join(s.removeprefix('mend ') for s in steps)}")

    def do_flip_bit(self, words: list[str]) -> None:
        if len(words) not in (2, 3) or not all(w.isdigit() for w in words[1:]):
            raise Refused("specify file, byte offset, and optional bit, e.g. `flip-bit /tmp/state 0 7`")
        at, bit = int(words[1]), int(words[2]) if words[2:] else 0
        self.machine.flip_bit(words[0], at, bit)
        self.says_on(self.number, "flip_bit", words[0], at, bit)
        self.say(f"flipped bit {bit} of byte {at} of {words[0]}")

    def do_gc(self, words: list[str]) -> None:
        p = self.process_named([])
        p.collect(soft=words == ["soft"])
        self.says_on((self.number, p.number), "collect", *([True] if words == ["soft"] else []))

    def do_undo(self, words: list[str]) -> None:
        n = int(words[0]) if words else 1
        if not self.undo:
            raise Refused("already at the start of the session")
        if not 0 < n <= len(self.undo):
            raise Refused(f"only {len(self.undo)} commands to undo")
        self.back_to(self.undo[-n])
        del self.undo[-n:]
        self.show_place()

    def do_snapshot(self, words: list[str]) -> None:
        if words:
            self.kept[words[0]] = (self.state(), list(self.recorded), self.steps())
        for name, (_, _, steps) in self.kept.items() if not words else ():
            self.say(f"{name}: after {steps} steps")
        if not (words or self.kept):
            self.say("no snapshots: `snapshot NAME` saves the current state")

    def do_restore(self, words: list[str]) -> None:
        if words[0] not in self.kept:
            raise Refused(f"no snapshot named {words[0]}{near(words[0], self.kept)}")
        state, done, _ = self.kept[words[0]]
        self.back_to(state)
        self.recorded = list(done)
        self.show_place()

    def do_bookmark(self, words: list[str]) -> None:
        if words:
            self.world.bookmark(words[0], " ".join(words[1:]), None if self.thread.is_gone else self.thread)
            return
        for b in self.world.bookmarks:
            at = f", {b.thread.name or b.thread}" if b.thread else ""
            self.say(f"{b.name}: step {b.step}{at}{': ' if b.note else ''}{b.note}")
        if not self.world.bookmarks:
            self.say("no bookmarks: `bookmark NAME [NOTE]` names the current moment")

    def do_goto_bookmark(self, words: list[str]) -> None:
        there = self.world.go_to_bookmark(words[0])
        if there.thread:
            self.who, self.number = there.thread.who, there.thread.who[0]
        self.call = 0
        if there.note:
            self.say(there.note)
        self.show_place()

    def do_delete_bookmark(self, words: list[str]) -> None:
        if not self.world.delete_bookmark(words[0]):
            raise Refused(f"no bookmark named {words[0]}{near(words[0], [b.name for b in self.world.bookmarks])}")

    def do_save(self, words: list[str]) -> None:
        self.world.save(words[0])

    def do_script(self, words: list[str]) -> None:
        self.say("\n".join(self.world.script()) or "nothing yet")

    def do_load(self, words: list[str]) -> None:
        self.world = World.load(words[0])
        self.world.history = True
        self.replays = self.replays and can_replay(self.world)
        self.world.observe(self.is_observed)
        self.who, self.call, self.recorded = at_work(self.world).who, 0, [f"load {shlex.quote(words[0])}"]
        self.number = self.who[0]
        self.printed = {m.number: len(m.console) for m in self.world.machines}
        self.made, self.before, self.did = _export.Made(words[0], is_saved=True), self.world.script(), []
        self.show_place()
        if self.world.bookmarks:
            self.do_bookmark([])

    def do_save_commands(self, words: list[str]) -> None:
        with open(words[0], "w", encoding="utf-8") as f:
            f.write("".join(f"{line}\n" for line in self.recorded))

    def do_export_test(self, words: list[str]) -> None:
        self.catch_up()
        if self.made is None:
            raise Refused("initial state of session is unknown")
        if self.world.script()[:len(self.before)] != self.before:
            raise Refused("current state precedes saved snapshot; step forward to it first")
        m = self.world.machines[0]
        ends = [("console", m.console), ("status", m.status)] if m.status is not None else []
        text = _export.test_of(words[0], self.made, self.did, self.asked, ends)
        with open(words[0], "x", encoding="utf-8") as f:
            f.write(text)
        self.say(f"wrote {words[0]}")


class Effect(enum.Enum):
    """What a command changes."""
    #: Nothing: it shows something, or keeps it.
    NONE = enum.auto()
    #: What the debugger looks at, holds or stops at. `save-commands` writes the command.
    SESSION = enum.auto()
    #: The world. `save-commands` writes the command, and `undo` goes back over it.
    WORLD = enum.auto()
    #: The world, and what `save-commands` writes. `undo` goes back over it.
    HISTORY = enum.auto()


class Command(NamedTuple):
    run: Callable[[Debugger, list[str]], None]
    effect: Effect = Effect.NONE
    short: tuple[str, ...] = ()
    #: Without words after it, it only shows something: then its effect is none.
    shows_alone: bool = False


def effect_of(command: Command, words: list[str]) -> Effect:
    """What a command changes when these words follow it."""
    return Effect.NONE if command.shows_alone and not words else command.effect


#: The commands by their full names, in the order of `HELP`.
COMMANDS = {
    "help": Command(Debugger.do_help, short=("h",)),
    # inspect
    "threads": Command(Debugger.do_threads, short=("t",)),
    "thread": Command(Debugger.do_thread, Effect.SESSION),
    "where": Command(Debugger.do_where, short=("w", "bt")),
    "up": Command(Debugger.do_up),
    "down": Command(Debugger.do_down),
    "list": Command(Debugger.do_list, short=("l",)),
    "locals": Command(Debugger.do_locals),
    "print": Command(Debugger.do_print, short=("p",)),
    "set": Command(Debugger.do_set, Effect.WORLD),
    "visibility": Command(Debugger.do_visibility, short=("views",)),
    "gcroot": Command(Debugger.do_gcroot),
    "stop-reason": Command(Debugger.do_stop_reason, short=("why",)),
    "info": Command(Debugger.do_info, short=("look",)),
    "state": Command(Debugger.do_state),
    # what changed
    "changes": Command(Debugger.do_changes),
    "last-write": Command(Debugger.do_last_write, short=("who",)),
    "allocation-site": Command(Debugger.do_allocation_site, short=("born",)),
    "references": Command(Debugger.do_references, short=("refs",)),
    "traffic": Command(Debugger.do_traffic),
    "accesses": Command(Debugger.do_accesses),
    "access-log": Command(Debugger.do_access_log),
    "stale-loads": Command(Debugger.do_stale_loads),
    "unpaired-calls": Command(Debugger.do_unpaired_calls),
    "unsynced-outputs": Command(Debugger.do_unsynced_outputs, "unsynced-outputs"),
    "missed-notifications": Command(Debugger.do_missed_notifications),
    "lock-order-inversions": Command(Debugger.do_lock_order_inversions),
    "leaked-files": Command(Debugger.do_leaked_files),
    "timeline": Command(Debugger.do_timeline),
    "conflicts": Command(Debugger.do_conflicts),
    "tag": Command(Debugger.do_tag, Effect.SESSION),
    "untag": Command(Debugger.do_untag, Effect.SESSION),
    "trace": Command(Debugger.do_trace, Effect.SESSION, short=("observe",)),
    # run
    "stepi": Command(Debugger.do_stepi, Effect.WORLD, short=("si",)),
    "next": Command(Debugger.do_next, Effect.WORLD, short=("n", "line")),
    "step": Command(Debugger.do_step, Effect.WORLD, short=("s", "into", "i")),
    "finish": Command(Debugger.do_finish, Effect.WORLD, short=("o", "out")),
    "until": Command(Debugger.do_until, Effect.WORLD, short=("u",)),
    "continue": Command(Debugger.do_continue, Effect.WORLD, short=("c", "g", "go")),
    "profile": Command(Debugger.do_profile, Effect.WORLD),
    "suspend": Command(Debugger.do_suspend, Effect.SESSION, short=("hold",)),
    "resume": Command(Debugger.do_resume, Effect.SESSION, short=("free",)),
    "chaos": Command(Debugger.do_chaos, Effect.SESSION),
    "policy": Command(Debugger.do_policy, Effect.SESSION),
    "steps": Command(Debugger.do_steps, short=("can",)),
    "execute": Command(Debugger.do_execute, Effect.WORLD, short=("do",)),
    "drain": Command(Debugger.do_drain, Effect.WORLD),
    "flush": Command(Debugger.do_flush, Effect.WORLD, short=("settle",)),
    "fail": Command(Debugger.do_fail, Effect.WORLD),
    "delay": Command(Debugger.do_delay, Effect.WORLD),
    "stdin": Command(Debugger.do_stdin, Effect.WORLD, short=("type",)),
    # what comes from outside
    "tick": Command(Debugger.do_tick, Effect.WORLD),
    "skew-clock": Command(Debugger.do_skew_clock, Effect.WORLD, short=("clock",)),
    "power-cycle": Command(Debugger.do_power_cycle, Effect.WORLD, short=("power",)),
    "disk-space": Command(Debugger.do_disk_space, Effect.WORLD),
    "disk-latency": Command(Debugger.do_disk_latency, Effect.WORLD),
    "disk-bandwidth": Command(Debugger.do_disk_bandwidth, Effect.WORLD),
    "open-files": Command(Debugger.do_open_files, Effect.WORLD),
    "native-memory": Command(Debugger.do_native_memory, Effect.WORLD),
    "disconnect": Command(Debugger.do_disconnect, Effect.WORLD, short=("cut",)),
    "reconnect": Command(Debugger.do_reconnect, Effect.WORLD, short=("mend",)),
    "latency": Command(Debugger.do_latency, Effect.WORLD),
    "bandwidth": Command(Debugger.do_bandwidth, Effect.WORLD),
    "kill": Command(Debugger.do_kill, Effect.WORLD),
    "term": Command(Debugger.do_term, Effect.WORLD),
    "faults": Command(Debugger.do_faults, Effect.WORLD, shows_alone=True),
    "partition": Command(Debugger.do_partition, Effect.WORLD),
    "heal": Command(Debugger.do_heal, Effect.WORLD),
    "flip-bit": Command(Debugger.do_flip_bit, Effect.WORLD, short=("rot",)),
    "gc": Command(Debugger.do_gc, Effect.WORLD, short=("collect",)),
    # points
    "break": Command(Debugger.do_break, Effect.SESSION, short=("b",)),
    "watch": Command(Debugger.do_watch, Effect.SESSION),
    "catch": Command(Debugger.do_catch, Effect.SESSION),
    "delete": Command(Debugger.do_delete, Effect.SESSION),
    "until-thread": Command(Debugger.do_until_thread, Effect.WORLD, short=("begin",)),
    # reverse execution
    "reverse-next": Command(Debugger.do_reverse_next, Effect.WORLD, short=("rn", "rline")),
    "reverse-finish": Command(Debugger.do_reverse_finish, Effect.WORLD, short=("rf", "ro", "rout")),
    "reverse-step": Command(Debugger.do_reverse_step, Effect.WORLD, short=("rs",)),
    "reverse-stepi": Command(Debugger.do_reverse_stepi, Effect.WORLD, short=("rsi", "rstep")),
    "reverse-continue": Command(Debugger.do_reverse_continue, Effect.WORLD, short=("rc", "rgo")),
    "replay-continue": Command(Debugger.do_replay_continue, Effect.WORLD),
    "replay-next": Command(Debugger.do_replay_next, Effect.WORLD),
    "replay-stepi": Command(Debugger.do_replay_stepi, Effect.WORLD),
    "replay-finish": Command(Debugger.do_replay_finish, Effect.WORLD),
    "undo": Command(Debugger.do_undo, short=("back",)),
    "snapshot": Command(Debugger.do_snapshot, short=("keep",)),
    "restore": Command(Debugger.do_restore, Effect.HISTORY),
    "bookmark": Command(Debugger.do_bookmark, Effect.WORLD, shows_alone=True),
    "goto-bookmark": Command(Debugger.do_goto_bookmark, Effect.WORLD),
    "delete-bookmark": Command(Debugger.do_delete_bookmark, Effect.WORLD),
    "save": Command(Debugger.do_save),
    "load": Command(Debugger.do_load, Effect.HISTORY),
    "script": Command(Debugger.do_script),
    "save-commands": Command(Debugger.do_save_commands, short=("record",)),
    "export-test": Command(Debugger.do_export_test, short=("test",)),
    "machine": Command(Debugger.do_machine, Effect.SESSION),
}
FULL_NAMES = {short: name for name, command in COMMANDS.items() for short in command.short}
QUIT = ("quit", "q")


def full_name(word: str) -> str:
    """Of a command that may be a short form."""
    return FULL_NAMES.get(word, word)


def name_of(t: Thread) -> str:
    """A thread's name as a list of threads shows it. The thread that returned from `main` and waits for the others to end
    has the name that a thread dump of a JVM gives it: its own Thread object has ended."""
    if t._world._native.is_scripted(t.who[:2]):
        # A process that a script plays has no thread of a program: it goes by the name the script gave it.
        return f"{(t.process.command or ['process'])[0]} (played by the script)"
    return DESTROYS if t.ends_jvm else t.name or ""


def position(t: Thread) -> Optional[tuple]:
    """Where a thread stands: how many calls deep, and before which instruction of which method."""
    calls = [] if t.is_gone else t.calls
    return (len(calls), calls[0].class_name, calls[0].method, calls[0].descriptor, calls[0].bytecode) if calls else None


def leaves(t: Thread, points: list) -> bool:
    """The thread does one step from a point that it stands at. False: it still stands there, because it cannot go or because
    the step only prepared its instruction, such as linking a class. A run then takes it as `past`."""
    before = position(t)
    if t.can_go:
        t.step()
    return t.is_gone or position(t) != before or not t.is_at(*points)


def is_the_jdks(name: str, by: Optional[str], made: bool = False) -> bool:
    """Whether a value in memory or an object is the JDK's own, which a list of what a program did can leave out.
    `name` is as `shop.Till@449696.balance` or `byte[]@29112[0]`, and `by` says who stored or made it, as
    `0/0/1 "Ann" at Till.pay:6, step 1248`, if that was observed. A field of one of the program's classes is the
    program's. An element of an array, and an object that is made, are the program's if the program's own code stored
    or made them; if that is not known, an array of numbers and an object of a program's class are."""
    place = by.rsplit(" at ", 1)[-1] if by and " at " in by else None
    by_jdk = None if place is None else is_jdk_class(place) or place.startswith("the JVM")
    is_array = "[]@" in name
    if name.startswith("memory@") or name.endswith(".class") or not re.match(r"[\w$.]+(\[\])*[@.]", name):
        # Memory outside the heap, the object that stands for a class, a text, a word of the JVM's own.
        return True
    if is_array or made:
        return is_jdk_class(name) if by_jdk is None else by_jdk and (is_array or is_jdk_class(name))
    return is_jdk_class(name)


def steps_in(script: list[str]) -> int:
    """How many steps the lines of a world's script are: a run is as many as it says, and a change is none."""
    return sum(int(line.split()[1]) if line.startswith("run ") else line != "changed" for line in script)


def can_replay(world: World) -> bool:
    """Whether all that a world did can be done again from its history: not in the real world, nor what a script did as a
    process that it plays."""
    native = world._native
    return not native.is_live() and not any(native.is_scripted(p._id) for m in world.machines for p in m.processes)


def at_work(world: World) -> Thread:
    """The thread to look at in a saved world: one that is in the program's own code, rather than waiting in the JDK's. Once the
    program has ended, its first."""
    def own(call: determino.Call) -> bool:
        return call.line is not None and not call.class_name.startswith(("java.", "jdk.", "sun."))

    there = [t for t in world.threads if not t.is_gone and t.calls]
    # Else a thread of a program, before one of a process that a script plays.
    first = next((t for t in world.threads if not world._native.is_scripted(t.who[:2])), Thread(world, (0, 0, 0)))
    return next((t for t in there if own(t.calls[0])), None) or next(
        (t for t in there if any(own(c) for c in t.calls)), first)


def words_of(line: str) -> list[str]:
    """As a shell takes a line apart, but that a backslash is one: paths on Windows have them."""
    s = shlex.shlex(line, posix=True, punctuation_chars=False)
    s.whitespace_split, s.commenters, s.escape = True, "", ""
    return list(s)


def java_way(p: argparse.ArgumentParser, args: list[str]) -> tuple[list[str], Optional[tuple[str, list[str]]]]:
    """With -cp, the words are as those of `java`: all after the main class is the program's, whatever it begins with."""
    if not any(w.split("=")[0] in ("-cp", "-classpath") for w in args):
        return args, None
    n = 0
    while n < len(args) and args[n].startswith("-"):
        action = p._option_string_actions.get(args[n].split("=")[0])
        n += 1 if "=" in args[n] or action is None or action.nargs in (0, "?") else 2
    return args[:n], ("".join(args[n:n + 1]), args[n + 1:])


def overrides(path: str, names: list[str]) -> str:
    """For whoever wonders why a world isn't as its file says; empty if it is."""
    return f"{path}: overridden by options: {', '.join(names)}" if names else ""


def show(a: argparse.Namespace, address: Optional[tuple[str, int]] = None, **launch: object) -> int:
    """The screen: on the terminal, or with --print as text. With an address, of the debugger that listens there."""
    from determino import screen
    try:
        if a.print:
            width, height = map(int, a.size.split("x"))
            # The screen's lines and arrows are no part of what a Windows console writes by itself.
            if hasattr(sys.stdout, "reconfigure"):
                sys.stdout.reconfigure(encoding="utf-8")
            print(screen.printed(a.keys, width, height, a.frames, address, **launch))
            return 0
        return screen.run(address, **launch)
    except (ValueError, OSError, screen.Refusal) as e:
        print(e, file=sys.stderr)
        return 2


def attach(a: argparse.Namespace) -> int:
    """The screen for a debugger in another process, which has the program."""
    host, _, port = a.attach.rpartition(":")
    if not port.isdigit():
        print(f"--attach takes a port, or a host and a port as in localhost:4711, not {a.attach!r}", file=sys.stderr)
        return 2
    return show(a, (host or "127.0.0.1", int(port)))


def serve(port: int, launch: dict) -> int:
    """No screen: the program waits at a port for screens and editors, one after the other, until Ctrl-C."""
    from determino import dap
    try:
        return dap.serve(port, launch, lambda words: print(words, flush=True))
    except KeyboardInterrupt:
        return 0
    except (ValueError, OSError) as e:
        print(e, file=sys.stderr)
        return 2


def command() -> int:
    """The command `determino`, as it is installed: `main` with the words of the command line."""
    return main(sys.argv[1:])


def main(args: list[str]) -> int:
    p = argparse.ArgumentParser(
        prog="determino", allow_abbrev=False,
        usage="determino [OPTION...] -cp CLASSPATH MAIN [ARGUMENT...]\n       determino [OPTION...] --world FILE\n       determino [OPTION...] --load FILE\n"
              "       determino --attach PORT",
        description="A debugger for a Java program and the machine it is on. On a terminal it is one screen with a page for "
                    "each part of the machine; with --line, or without a terminal, it reads commands line by line.")
    p.add_argument("files", nargs="?", help="without -cp: directory of classes or JAR file")
    p.add_argument("main", nargs="?", default="", help="main class name")
    p.add_argument("arguments", nargs="*", help="arguments passed to main; after -cp MAIN, all that follows")
    p.add_argument("-cp", "-classpath", dest="path", metavar="CLASSPATH",
                   help=f"directories of classes and JAR files, separated by `{os.pathsep}`, as for `java`")
    p.add_argument("--world", metavar="FILE", help="a world file, such as world.json: the program and its machine as JSON; options given here override it")
    p.add_argument("--load", nargs="?", const=True, metavar="FILE", help="a world saved with `save FILE` or --save")
    p.add_argument("--class-path", help="comma-separated entries within the directory")
    add_machine_options(p)
    p.add_argument("--option", action="append", default=[], help="JVM option, e.g. --option=-Dname=value")
    p.add_argument("--processors", type=int)
    p.add_argument("--bits", type=int, help="word size in bits (use 32 for a 32-bit processor)")
    p.add_argument("--ipv6", action="store_true", help="enable IPv6 on the emulated machine")
    p.add_argument("--quirk", action="append", default=[], metavar="NAME[:off]",
                   help="enable or disable a JVM or system quirk (see docs for the list)")
    p.add_argument("--gc", action="store_true", help="allow garbage collection to run at any point")
    p.add_argument("--source", help="root directories of Java source packages")
    p.add_argument("--no-observe", action="store_true",
                   help="do not record writes and allocations, which `last-write` and `allocation-site` show")
    p.add_argument("--screen", action="store_true", help="full-screen debugger; the default in a terminal")
    p.add_argument("--line", action="store_true", help="line debugger: reads commands from a prompt or standard input")
    p.add_argument("--commands", help="file of initial commands for the line debugger")
    p.add_argument("--print", action="store_true", help="print the screen as text after applying --keys, without a terminal")
    p.add_argument("--keys", default="", help="keys for --print, as in \"n n 3 down enter :look disk\"")
    p.add_argument("--size", default="120x40", metavar="WIDTHxHEIGHT", help="size of the screen for --print (default 120x40)")
    p.add_argument("--frames", action="store_true", help="with --print: print the screen after each key")
    p.add_argument("--jdb", action="store_true", help="use the JDK's jdb instead of the built-in debugger")
    p.add_argument("--listen", type=int, metavar="PORT",
                   help="listen on this port for a JDWP debugger (such as an IDE)")
    p.add_argument("--serve", type=int, metavar="PORT",
                   help="without a screen: listen on this local port for a debugger started with --attach, or for an "
                        "editor that speaks the Debug Adapter Protocol; 0 selects a free port")
    p.add_argument("--attach", metavar="[HOST:]PORT", help="connect the full-screen debugger to one started with --serve")
    # So that an option that was given is told from one that wasn't.
    p.set_defaults(memory=None, jvm=None)
    ours, java = java_way(p, args)
    a = p.parse_args(ours)
    if java is not None:
        a.main, a.arguments = java
    if a.path is not None:
        a.files = a.path
    if a.load is True:
        a.load = a.files
    if a.attach:
        if a.load or a.files or a.serve is not None:
            p.error("--attach takes the program of the debugger that it attaches to: do not specify one here")
        return attach(a)
    if not (a.load or a.files or a.world):
        p.error("a class path (-cp), a world file (--world) or a saved world (--load) is required")
    if a.world and (a.load or a.files):
        p.error("--world names the file that has the class path and the main class: do not specify --load or a class path as well")
    print_any_letter()
    quirks = {q.removesuffix(":off"): not q.endswith(":off") for q in a.quirk}
    is_line = a.line or a.commands or a.jdb or a.listen is not None
    if a.serve is not None or a.screen or a.print or not is_line and sys.stdin.isatty() and sys.stdout.isatty():
        given = {"jdk": a.jdk, "args": a.arguments, "vmArgs": a.option, "seed": a.seed, "processors": a.processors, "bits": a.bits,
                 "gc": True if a.gc else None, "quirks": quirks, "classPathWithin": a.class_path, "ipv6": a.ipv6 or None,
                 "observe": not a.no_observe}
        launch = dict(mainClass=a.main, classPath=a.files or ".", sourcePaths=[a.source or "."], memory=a.memory, jvm=a.jvm,
                      session=a.load, worldFile=a.world, **given)
        if a.serve is not None:
            return serve(a.serve, launch)
        return show(a, **launch)
    try:
        if a.load:
            world = World.load(a.load)
            made = _export.Made(a.load, is_saved=True)
        else:
            world = World()
            a.memory, a.jvm = a.memory or (None if a.world else "plain"), a.jvm or (None if a.world else "hotspot")
            options = {"class_path": a.class_path, "memory": a.memory, "jdk": a.jdk, "options": a.option, "arguments": a.arguments,
                       "seed": a.seed, "processors": a.processors, "bits": a.bits, "jvm": a.jvm, "ipv6": a.ipv6,
                       "gc": True if a.gc else None, "quirks": quirks}
            usual = {"memory": "plain", "jvm": "hotspot"}
            if a.world:
                over = {k: v for k, v in options.items() if v or v == 0 and k == "seed"}
                made = _export.Made(a.world, options=over, is_setup=True)
                overridden, a.main, _ = world._add_from_file(a.world, over)
                if overridden:
                    print(overrides(a.world, overridden))
            else:
                made = _export.Made(a.files, a.main, {k: v for k, v in options.items() if v and v != usual.get(k) or v == 0 and k == "seed"})
                world.java(a.files, a.main, **made.options)
    except (ValueError, OSError) as e:
        print(e, file=sys.stderr)
        return 2
    if a.jdb or a.listen is not None:
        try:
            return jdb.run(world, a.jdk, a.source) if a.jdb else jdb.listen(world, a.listen)
        except (ValueError, OSError) as e:
            print(e, file=sys.stderr)
            return 2
    d = Debugger(world, a.source, made=made, observes=not a.no_observe)
    if not a.load:
        # As on the full screen: a session begins at the program's first line, not at the JVM's first step.
        d.command(f"until {a.main}.main")
    if a.commands:
        with open(a.commands, encoding="utf-8") as f:
            for line in f:
                # As at the prompt, where an empty line says the last command again, but here it is only an empty line.
                if line.strip():
                    print(f"> {line.strip()}")
                    if not d.command(line):
                        return 0
    return interact(d)


def interact(d: Debugger) -> int:
    """Reads commands for a debugger from standard input until `quit` or the end of the input."""
    prompt = "> " if sys.stdin.isatty() else ""
    if prompt:
        try:
            import readline  # noqa: F401
        except ImportError:
            pass
        print("type help for available commands")
    while True:
        try:
            line = input(prompt)
        except EOFError:
            return 0
        except KeyboardInterrupt:
            print()
            continue
        if not d.command(line):
            return 0

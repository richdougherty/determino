"""A debugger like jdb and gdb, for all of a world: its programs, its memory, its disks, and its network.

It can also go back: each command begins with a copy of the world, and `back` returns to one."""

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
from determino import Array, NotModelled, NotReached, Object, Thread, World, address, fields
from determino import _export, _state
from determino._expressions import Refused, Scope
from determino._names import Names, near
from determino._options import add_machine_options, print_any_letter
from determino._points import Point, as_point, points_by_thread, typed
from determino._reached import is_jdk_class
from determino._thread import is_pattern

HELP = """\
where it stands
  threads (t)            all threads; `thread N` makes one the current one
  where (w) [N]          the calls that a thread is in; `up` and `down` choose one of them
  list (l)               the source around the line, if the source is beside the classes or in a --source directory
  locals                 the current call's locals
  print (p) WHAT         a local by its name (javac -g) or as #1, Class.field, @ADDRESS; then .field and [index]
  set WHAT = VALUE       gives a local, a field or an element another value, which no step of the program does
  views WHAT             the same place as each thread has it: what its next load may give, and stores that are on their way
  gcroot WHAT            what keeps this object from being collected: a line for each holder, from a static field or a local on
  why                    why nothing goes on: the program is over, threads are deadlocked, only time is left, or threads
                         wait for something that nothing brings; and each thread that waits, on what, and who holds it
  look [WHAT] [TEXT]     a component: {components}; only the lines with TEXT
  state [PATH] [DEPTH]   the world's own state, every field by its name: `state machines/0/disk 2`; keys and indexes
                         with `/` between them, and so many levels deep

going on
  step (s) [TIMES]       the current thread's next steps, each a single access to memory, a lock or the system
  line (n, next) [all]   to its next line of source, over calls. With `all`, all threads go on, not only this one
  into (i) [all]         the same, but into calls
  out (o) [all]          until the current call has returned to its caller
  until (u) POINT...     the current thread alone, until it stands at one of these
  go (g) [POINT...]      all that aren't held, until a point or a breakpoint, or until nothing can happen
                         (the current thread first leaves the point that it stands at)
  profile [POINT...]     as `go`, and then which methods took the steps
  hold N..., free N...   these threads stand still, or no longer. `hold disk`: what programs don't sync stays unsafe; `hold network`:
                         what a socket sends stays on its way until `do arrive ...` or `do deliver ...`; `hold time`: no time goes by
  chaos SEED, chaos off  from now on `go` runs in a legal but unusual way: threads in a random order for random lengths, stores
                         and network data late and in pieces, short reads and writes, waits that end early or late
  can                    each thing that can happen next: threads, stores on their way, the disk, packets, time
  do STEP                one of these
  drain [N...]           what these threads stored or put off, and nobody else sees yet, comes to memory
  settle                 all of the machine's stores are in memory, and all its threads have seen them
  fail [ERROR]           what the current thread stands before fails: a call, a new object, a thread's start, or a
                         system call with this error, such as EIO
  delay SECONDS          the system call that the current thread stands before takes so long; 0: no longer
  type TEXT              somebody types a line at the console

what comes from outside, on the current machine
  tick SECONDS           so much time goes by
  clock SECONDS          somebody puts the wall clock forward by so much; or back, with a minus
  power                  the power fails, and the machine starts again with what its disk kept
  disk-space PAGES       its disk is full but for so many pages of 4096 bytes; `disk-space all`: no longer
  disk-latency SECONDS   each call that waits for its drive, as `FileChannel.force` does, takes so long; 0: no time
  open-files COUNT       each process can have so many files and sockets open; `open-files default`: the usual 1024
  cut N, mend N          nothing gets from this machine to machine N any more, nor back; or it does again
  latency N SECONDS      what this machine and machine N send each other takes so long from now on; 0: no time
  kill [N], term [N]     process N ends at once; or is asked to, as by Ctrl-C. Without N: the current thread's
  faults [N | STEP]      the faults that can be done now, under NETWORK, CALL, THREAD, PROCESS and MACHINE, each with its
                         number and its step; with a number of that list or a step of it, that one is done
  partition 0,1 2        every link between machines of different groups is cut; a machine in no group is alone
  heal                   every link that is cut is mended
  rot FILE BYTE [BIT]    one bit of a byte of a file is another on the drive, though nobody wrote it; BIT is 0 to 7
  collect [soft]         the garbage collector lets go of what nobody can reach; softly reached objects, too
  empty line             the last command again

what changed
  changes [NAME] [all]   what the last command changed: values in memory, new objects, threads, the console; with NAME,
                         what differs from the moment kept under that name. Without `all`, what the JDK's own code
                         stored and made in its own classes is counted, not listed
  who WHAT               who stored the value last: the thread, the method and line, and the step. WHAT is a static field,
                         a field of an object or an element, as for `print`
  born WHAT              where the object was made: the thread, the method and line, and the step
  references (refs) WHAT the fields and elements that refer to the object, not local variables
  accesses POINT...      what the current thread would load, store and lock if it went on alone from here to a point;
                         nothing moves
  conflicts THREAD POINT... where the current thread and that one meet, each on its way to a point: the values that one of
                         them stores and the other uses, and the monitors that both take. They are the places to hold one at
  traffic [PORT [COUNT]] what threads read from TCP connections and wrote to them, each with the thread and where it
                         stood: of all connections or of those of a port, the last 20 or COUNT
  tag WHAT NAME          a name for the object, shown after its address wherever it is printed; `tag` lists the names
  untag NAME             takes the name away
  observe on, observe off   whether `who`, `born`, `traffic` and `changes` tell who did it; once off, on again only from then on

points
  Class.method   Class.method:12   Class:12   store Class.field   load Class.field   swap ...   lock Class   new Class
  break (b) [POINT]      `go` stops there too; without a point: all of them. `delete N` takes one away
  watch Class.field      a breakpoint before each write of a field, of any object; `watch changes Class.field`: before
                         each write that gives it another value
  catch [CLASS]          `go` stops before an exception of this class or a subclass is thrown, or any; `catch off`: no longer
  begin [NAME]           all go on until a thread of this name begins

there and back
  rline (rn) [TIMES]     back to where the current thread began the line before, over calls
  rout (ro) [TIMES]      back to where the current call was made, before it
  rstep (rs) [TIMES]     back to before its last step
  rgo (rc) [POINT...]    back to the last time that a thread stood at one of these or at a breakpoint; `rgo store Class.field`
                         is who wrote it last
  replay-continue [POINT...], replay-next [TIMES], replay-step [TIMES], replay-finish
                         forward again through what was gone back over, where all threads do what they did
  back [TIMES]           before the last command that changed something
  keep NAME, restore NAME   a name for this moment, and back to it; `keep` alone lists the names and their step counts
  save FILE, load FILE   the whole session: the world, and what there is to go back over
  script                 what was done, step by step and run by run, as `follow` in a script takes it
  record FILE            the commands that led here, for --commands
  test FILE              a test that does the same: `test test_till.py` in Python, `test TillTest.java` for JUnit. What was printed
                         since the last command that changed something is what it asserts
  machine N              look at another machine
  quit (q)"""

#: What `hold` takes besides threads.
PARTS = ("disk", "network", "time")
#: The parts of a world that `faults` lists faults under, in its order.
FAULT_PARTS = ("network", "call", "thread", "process", "machine")
#: So many commands can be gone back over.
MAX_UNDO = 100
#: Steps of one `go`: a few seconds.
MAX_STEPS = 10_000_000
#: So many lines of each part of `changes`.
MAX_CHANGES = 200
#: The name of the thread that has returned from `main` and waits for the others to end, in a thread dump of a JVM.
DESTROYS = "DestroyJavaVM"


#: The words that a point written as text can begin with, before a name.
#: So many places `accesses` lists.
TOUCHES = 40

POINT_WORDS = ("returns", "throws", "new", "begins", "says", "load", "store", "swap", "lock", "try", "unlock", "wait",
               "woken", "again", "notify", "reads", "writes", "changes")


class Debugger:
    def __init__(self, world: World, source: Optional[str] = None, say: Callable[[str], None] = print,
                 made: Optional[_export.Made] = None, observes: bool = True):
        self.world, self.source, self.out = world, source, say
        world.history = True
        #: Whether the session can say who stored a value and who made an object.
        self.observes = observes
        #: It finds that out when it is asked, by doing the run again: the world itself isn't observed. Not once `observe off`
        #: and `observe on` have said from when on.
        self.replays = can_replay(world)
        world.observe(self.is_observed)
        #: The names given to objects by machine, process and address, each with what tells that it is still that object.
        self.tags: dict[tuple[int, int, int], tuple[str, tuple]] = {}
        self.who = at_work(world).who if world.threads else (0, 0, 0)
        self.number = self.who[0]
        self.call = 0
        self.points: list[determino.Point] = []
        self.held: set[tuple[int, int, int]] = set()
        self.held_parts: set[str] = set()
        self.chaos: Optional[int] = None
        self.undo: list[tuple] = []
        self.kept: dict[str, tuple] = {}
        #: The classes of exceptions that `go` stops before; an empty name is any class.
        self.catches: list[str] = []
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
        return self.world.copy(), self.number, self.who, (set(self.held), set(self.held_parts), self.chaos), dict(self.printed), len(self.recorded)

    def back_to(self, state: tuple) -> None:
        world, self.number, self.who, held, printed, n = state
        # It may be gone back to again.
        self.world, self.printed, self.call = world.copy(), dict(printed), 0
        self.world.observe(self.is_observed)
        self.held, self.held_parts, self.chaos = set(held[0]), set(held[1]), held[2]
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
        except (Refused, NotReached, NotModelled, ValueError, IndexError, KeyError, TypeError, OverflowError, OSError) as e:
            kind = "not modelled: " if isinstance(e, NotModelled) else ""
            self.say(f"{kind}{e}")
            # These two went on until then.
            done = isinstance(e, (NotModelled, NotReached))
        if done and effect in (Effect.WORLD, Effect.SESSION):
            self.recorded.append(line)
        if state is not None:
            self.catch_up(self.how if done else None)
            # A command that was refused and changed nothing leaves nothing to go back over.
            if done or not self.world.same_as(state[0]):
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
            first = re.match(r"  (\w+)", line)
            within = first[1] == name if first else within and line.startswith("   ")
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
            raise Refused("there is no such call")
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
        text = self.machine.file(f"/app/{name}")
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
            raise Refused('set what? As `set Till.balance = 3`, `set name = "x"`')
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

    def do_views(self, words: list[str]) -> None:
        v = self.scope.views(" ".join(words))
        rows = [("in memory", repr(v.in_memory), "")]
        for t in v.threads:
            may = " or ".join(map(repr, t.may_load)) or "nothing yet"
            own = ", ".join("not known yet" if o is None else repr(o) for o in t.on_its_way)
            rows.append((str(t.thread.name or t.thread), may, f"on its way: {own}" if own else ""))
        widths = [max(len(r[i]) for r in rows) for i in (0, 1)]
        self.say(f"{'volatile ' if v.is_volatile else ''}{v.name}")
        for a, b, c in rows:
            self.say(f"  {a:{widths[0]}}  {b:{widths[1]}}  {c}".rstrip())

    def do_gcroot(self, words: list[str]) -> None:
        what = self.scope.read(" ".join(words))
        if not isinstance(what, Object):
            raise Refused(f"{' '.join(words)} is not an object")
        for line in what._process.gc_root_path(what) or ["nothing: a collection can take it"]:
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
                raise Refused(f"nothing kept as {name}{near(name, self.kept)}")
            return self.kept[name][0][0]
        return self.undo[-1][0] if self.undo else None

    def changes(self, name: Optional[str] = None, all: bool = False) -> dict:
        """What differs from the earlier world, as `rows` for a list: each has its `text` and its `kind`, which is `head`,
        `memory`, `object`, `thread`, `console` or `more`. A row of memory or of an object says where it is: `machine`,
        `process` and `address`. `back` says that the earlier world is the later of the two: the session went back.
        Without `all`, the values and objects that are the JDK's own (`is_the_jdks`) are counted in a row, not listed."""
        before = self.earlier(name)
        if before is None:
            return {"rows": [{"text": "nothing has been done yet", "kind": "more"}], "back": False}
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

        notes = self.notes if found["cells"] or found["made"] and not back else None
        memory = [self.cell_row(c, back, notes) for c in found["cells"]]
        part("MEMORY", memory, found["cells_in_all"] - len(memory), "values")
        made = [] if back else [self.object_row(o, notes) for o in found["made"]]
        part("OBJECTS", made, found["made_in_all"] - len(made), "objects")
        if back and found["made_in_all"]:
            rows += [{"text": "OBJECTS", "kind": "head"}, {"text": f"  {found['made_in_all']} are not made yet", "kind": "more"}]
        later = before if back else self.world
        part("THREADS", [self.thread_row(Thread(later, tuple(who)), moved, back) for who, moved in found["threads"]])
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
        text = self.named(f"  {c['name']} = {value} (was {was}){f'  by {by[4]}' if by else ''}", of)
        jdk = is_the_jdks(c["name"], by[4] if by else None)
        return {"text": text, "kind": "memory", "machine": of[0], "process": of[1], "address": c["at"], "jdk": jdk}

    def object_row(self, o: dict, notes) -> dict:
        of = tuple(o["of"])
        by = notes.origin(*of, o["at"], True)
        text = self.named(f"  new {o['name']}{f'  by {by[4]}' if by else ''}", of)
        jdk = is_the_jdks(o["name"], by[4] if by else None, made=True)
        return {"text": text, "kind": "object", "machine": of[0], "process": of[1], "address": o["at"], "jdk": jdk}

    @staticmethod
    def thread_row(t: Thread, moved: object, back: bool) -> dict:
        if isinstance(moved, dict):
            a, b = (place or "its beginning" for place in (reversed(moved["Went"]) if back else moved["Went"]))
            what = f"went on in {b}" if a == b else f"{a} -> {b}"
        else:
            what = {("Began", False): "began", ("Ended", False): "ended", ("Began", True): "has not begun yet",
                    ("Ended", True): "has not ended yet"}[str(moved), back]
        return {"text": f"  {'/'.join(map(str, t.who))} {name_of(t)}: {what}", "kind": "thread"}

    def origin_said(self, of: tuple[int, int], at: int, made: bool = False) -> str:
        """Who stored last to the value at an address, or who made the object there; or why that is not known."""
        found = self.notes.origin(*of, at, made)
        if found:
            return f"{'made' if made else 'stored'} by {found[4]}"
        if not self.observes:
            return "not observed: `observe on` notes it from then on"
        return "made before observing began" if made else "not stored to since observing began"

    def do_who(self, words: list[str]) -> None:
        text = " ".join(words)
        at = self.scope.address(text)
        value = self.scope.read(text)
        self.say(f"{text} = {value!r}: {self.origin_said(self.thread.process._id, at)}")

    def do_traffic(self, words: list[str]) -> None:
        if words and not all(w.isdigit() for w in words[:2]):
            raise Refused("traffic [PORT [COUNT]]: the reads and writes of connections, of a port, the last so many")
        port, count = (int(words[0]) if words else None), (int(words[1]) if words[1:] else 20)
        found = determino.World._traffic(self.notes, port)
        if not found:
            self.say("no bytes read from or written to a connection" + (f" of port {port}" if port else "")
                     + ("" if self.observes else "; the world is not observed: `observe on`"))
        for t in found[-count:]:
            self.say(str(t))

    def do_accesses(self, words: list[str]) -> None:
        points = self.checked(self.points_in(words))
        if not points:
            raise Refused("accesses POINT...: what the current thread would load, store and lock from here to a point")
        found = self.thread.accesses(*points)
        self.say(f"{found.steps} steps" + ("" if found.reached else ", and the point was not reached"))
        for t in found.places[:TOUCHES]:
            self.say(f"{t.name}: {t}")
        if len(found.places) > TOUCHES:
            self.say(f"... and {len(found.places) - TOUCHES} more places")

    def do_conflicts(self, words: list[str]) -> None:
        if len(words) < 2:
            raise Refused("conflicts THREAD POINT...: where the current thread and that one meet, each on its way to a point")
        other, points = self.threads_named(words[:1])[0], self.checked(self.points_in(words[1:]))
        mine, theirs = self.thread.accesses(*points), other.accesses(*points)
        for found, t in ((mine, self.thread), (theirs, other)):
            if not found.reached:
                self.say(f"{name_of(t) or t._step_id} did not reach the point alone: its {found.steps} steps until then count")
        shared = mine.conflicts_with(theirs)
        for s in shared:
            self.say(str(s))
        if not shared:
            self.say("nothing that one of them stores and the other loads or stores, and no monitor that both use")

    def object_named(self, text: str) -> Object:
        value = self.scope.read(text)
        if not isinstance(value, Object):
            raise Refused(f"{text} is {value!r}, which has no address here: only an object or an array has")
        return value

    def do_born(self, words: list[str]) -> None:
        found = self.object_named(" ".join(words))
        self.say(f"{found!r}: {self.origin_said(found._process._id, address(found), True)}")

    def do_references(self, words: list[str]) -> None:
        if not words:
            raise Refused("references WHAT: the fields and elements that refer to the object")
        found = self.object_named(" ".join(words))
        places = found._process.references_to(found, 101)
        self.say("\n".join(places[:100] + ["and more"] * (len(places) > 100))
                 or f"no field and no element refers to {found!r}; a thread's local variables are not looked at")

    def do_observe(self, words: list[str]) -> None:
        if words in (["on"], ["off"]):
            if self.observes != (words == ["on"]):
                self.observes, self.replays = not self.observes, False
                self.world.observe(self.observes)
        elif words:
            raise Refused("observe on, or observe off")
        self.say(f"observing is {'on' if self.observes else 'off'}")

    def do_tag(self, words: list[str]) -> None:
        if len(words) == 1:
            raise Refused("tag what with which name? As `tag till first`; `tag` alone lists the names")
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
            raise Refused(f"untag which name? There {'are ' + ', '.join(name for name, _ in self.tags.values()) if self.tags else 'are none'}")
        self.tags = {k: v for k, v in self.tags.items() if v[0] != words[0]}

    def identity(self, of: tuple[int, int], at: int, notes=None) -> tuple:
        """What tells an object from another that is at the same address at another time: its class, and the step that made
        it if that is known."""
        found = self.world._native.thing(of, at)
        made = (notes or self.notes).origin(*of, at, True)
        return (found[1] if found else None, made[3] if made else None)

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

    def do_look(self, words: list[str]) -> None:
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
                self.say(f"... and {len(lines) - 200} more; specify what to look for")

    def do_why(self, _: list[str]) -> None:
        self.say(str(self.world.rest()))

    def rest_said(self) -> str:
        """Why nothing goes on, in a line and one for each thread that waits; nothing if the program is over or a thread
        can go, which only a held one can after a run."""
        rest = self.world.rest()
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
            self.say(f"... and {len(shown) - 400} more lines; specify a path further in")

    def do_step(self, words: list[str]) -> None:
        n = int(words[0]) if words else 1
        self.thread.step(n)
        self.how = [_export.Steps(self.who, n)]
        self.show_place()

    def do_line(self, words: list[str], how: str = "over") -> None:
        t = self.thread
        every, hold = words == ["all"], self.all_held if words else []
        ended = t.step_out(all=every, hold=hold) if how == "out" else t.next_line(how == "into", all=every, hold=hold)
        if not ended and not t.is_gone:
            why = self.rest_said().split("\n")[0] if ended.reason in ("idle", "blocked") else ""
            self.say(f"did not {'return' if how == 'out' else 'reach another line'}: {why or ended.reason}; `can` shows what can happen, and `line all` allows it")
        self.call = 0
        c = None if t.is_gone or not t.calls else t.calls[0]
        to = None if c is None or c.bytecode is None or not ended else Point("instruction", f"{c.class_name}.{c.method}", c.bytecode)
        hold = tuple(self.held_now) if words == ["all"] else None
        self.how = [_export.NextLine(t.who, how, hold, to)]
        self.show_place()

    @property
    def held_now(self) -> list[tuple[int, int, int] | str]:
        return [*sorted(self.held), *sorted(self.held_parts)]

    def do_into(self, words: list[str]) -> None:
        self.do_line(words, "into")

    def do_out(self, words: list[str]) -> None:
        self.do_line(words, "out")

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
            elif kind == "throws " and word in POINT_WORDS:
                # `throws` alone, of any exception, and then another point.
                found.append("throws")
                kind = f"{word} "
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
        if kind == "throws ":
            found.append("throws")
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

    def do_go(self, words: list[str]) -> None:
        self.run([*self.checked(self.points_in(words)), *self.points])

    def do_chaos(self, words: list[str]) -> None:
        if len(words) != 1 or words[0] != "off" and not words[0].isdigit():
            raise ValueError("chaos with which seed? A number, or `off`")
        self.chaos = None if words[0] == "off" else int(words[0])

    def do_profile(self, words: list[str]) -> None:
        with self.world.profile() as p:
            self.do_go(words)
        self.say(str(p))

    def run(self, points: list) -> None:
        t = self.thread
        waits = []
        how: list[_export.How] = []
        throws = self.caught()
        if (points or throws) and t.who not in self.held and not t.is_gone and t.is_at(*points, *throws):
            # It was stopped here before.
            can_go = t.can_go
            if not leaves(t, [*points, *throws]):
                waits.append(t)
            if can_go:
                how.append(_export.Steps(t.who, 1))
        ended = self.world._run_to(points_by_thread([*points, *throws]), self.all_held, max_steps=MAX_STEPS,
                                   chaos=self.chaos, past=waits)
        if not waits and ended.reason != "limit" and not throws:
            found = ended.thread.who if ended.thread else None
            self.how = [*how, _export.Go(tuple(map(as_point, points)), tuple(self.held_now), self.chaos, found)]
        if ended.thread:
            self.who, self.number, self.call = ended.thread.who, ended.thread.who[0], 0
            self.say(f"after {ended.steps} steps")
            self.show_place()
            if ended.point in throws:
                thrown = ended.thread.process.object_at(self.world._native.throws(ended.thread.who)[0])
                self.say(f"about to throw {determino.class_name(thrown)}")
        elif ended.reason == "limit":
            self.say(f"still running after {ended.steps} steps; run `go` again to continue, or `threads` to inspect threads")
            self.say_diagnostics(ended)
        elif ended.reason == "scripted":
            self.say(f"after {ended.steps} steps, {ended.woken} was woken from its wait, and no script is attached to it")
        else:
            held = f"; held: {', '.join(map(str, self.all_held))}" if self.all_held else ""
            self.say(f"after {ended.steps} steps, nothing more can happen{held}")
            self.say_diagnostics(ended)
            if why := self.rest_said():
                self.say(why)
            for m in self.world.machines:
                if m.processes and m.status is not None:
                    self.say(f"machine {m.number}: the program ended with {m.status}")

    def say_diagnostics(self, ended: determino.Ended) -> None:
        for d in ended.diagnostics:
            self.say(f"why: {d}")

    def caught(self) -> list[Point]:
        """Where the exceptions that `catch` named are thrown."""
        return [Point("throws", c) if c else Point("throws") for c in self.catches]

    def do_rgo(self, words: list[str]) -> None:
        points = [as_point(p) for p in self.checked(self.points_in(words))] or self.points
        if not points:
            raise Refused("missing target: specify a point or a breakpoint")
        at = self.world.reverse_continue(*points)
        if at is None:
            raise Refused("no thread has been there since the beginning")
        self.who, self.number, self.call = at.who, at.who[0], 0
        self.show_place()

    def do_rline(self, words: list[str]) -> None:
        for _ in range(int(words[0]) if words else 1):
            self.thread.reverse_next_line()
        self.call = 0
        self.show_place()

    def do_rout(self, words: list[str]) -> None:
        for _ in range(int(words[0]) if words else 1):
            self.thread.reverse_step_out()
        self.call = 0
        self.show_place()

    def do_rstep(self, words: list[str]) -> None:
        for _ in range(int(words[0]) if words else 1):
            self.thread.reverse_step()
        self.call = 0
        self.show_place()

    def do_replay_continue(self, words: list[str]) -> None:
        points = [as_point(p) for p in self.checked(self.points_in(words))] or self.points
        at = self.world.replay_continue(*points) if points else None
        if at is not None:
            self.who, self.number, self.call = at.who, at.who[0], 0
        elif points:
            self.say("no thread comes there again: this is the end of what was gone back over")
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

    def do_replay_step(self, words: list[str]) -> None:
        self.replay(Thread.replay_step, words)

    def do_replay_finish(self, words: list[str]) -> None:
        self.replay(Thread.replay_step_out, words)

    def do_begin(self, words: list[str]) -> None:
        self.run([determino.begins(" ".join(words))])

    def do_break(self, words: list[str]) -> None:
        for p in self.checked(self.points_in(words)):
            self.points.append(as_point(p))
        self.show_points()

    def show_points(self) -> None:
        for i, p in enumerate(self.points):
            self.say(f"{i} {typed(p)}")
        for c in self.catches:
            self.say(f"catch {c or 'any exception'}")
        if not (self.points or self.catches):
            self.say("no breakpoints")

    def do_watch(self, words: list[str]) -> None:
        kinds = ("store", "swap")
        if words[:1] == ["changes"] and len(words) == 2:
            kinds, words = ("changes",), words[1:]
        if len(words) != 1 or "." not in words[0]:
            raise Refused("watch what? A field, as `watch Till.balance`, or `watch changes Till.balance`")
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
            raise Refused("catch what? One class of exception, nothing for any, or `off`")
        self.show_points()

    def do_delete(self, words: list[str]) -> None:
        del self.points[int(words[0])]

    def do_hold(self, words: list[str]) -> None:
        # `pool-*` is every thread with such a name, including those that start later.
        parts = [w for w in words if w in PARTS or is_pattern(w)]
        threads = [w for w in words if w not in parts]
        if threads or not words:
            self.held.update(t.who for t in self.threads_named(threads))
        self.held_parts.update(parts)
        self.say(f"held: {', '.join(map(str, self.all_held))}")

    def do_free(self, words: list[str]) -> None:
        threads = [w for w in words if w not in PARTS and not is_pattern(w)]
        if threads or not words:
            self.held.difference_update(t.who for t in self.threads_named(threads))
        self.held_parts.difference_update(words)

    def do_can(self, _: list[str]) -> None:
        for step in self.world.possible_steps():
            self.say(f"{step:16} {self.world.describe(step)}")

    def do_do(self, words: list[str]) -> None:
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

    def do_settle(self, _: list[str]) -> None:
        self.machine.settle()
        self.says_on(self.number, "settle")

    def do_fail(self, words: list[str]) -> None:
        self.thread.fail(*words[:1])
        self.says_on(self.who, "fail", *words[:1])
        self.show_place()

    def says_on(self, what: tuple | int, method: str, *arguments: object) -> None:
        """What was done was this method, of a thread, a process or a machine."""
        self.how = [_export.On(what, method, arguments)]

    def do_type(self, words: list[str]) -> None:
        text = " ".join(words) + "\n"
        self.machine.type(text)
        self.says_on(self.number, "type", text)

    # What comes from outside

    def do_tick(self, words: list[str]) -> None:
        self.machine.tick(float(words[0]))
        self.says_on(self.number, "tick", float(words[0]))

    def do_clock(self, words: list[str]) -> None:
        self.machine.shift_clock(float(words[0]))
        self.says_on(self.number, "shift_clock", float(words[0]))

    def do_power(self, _: list[str]) -> None:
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

    def do_delay(self, words: list[str]) -> None:
        self.thread.delay(float(words[0]))
        self.says_on(self.who, "delay", float(words[0]))

    def do_open_files(self, words: list[str]) -> None:
        count = None if words[0] == "default" else int(words[0])
        self.machine.limit_open_files(count)
        self.says_on(self.number, "limit_open_files", count)

    def other_machine(self, words: list[str]) -> determino.Machine:
        n = int(words[0])
        if not 0 <= n < len(self.world.machines) or n == self.number:
            raise Refused(f"there is no other machine {n}")
        return self.world.machines[n]

    def do_cut(self, words: list[str]) -> None:
        self.world.cut(self.machine, self.other_machine(words))
        self.says_on(self.number, "cut", _export.OtherMachine(int(words[0])))

    def do_mend(self, words: list[str]) -> None:
        self.world.mend(self.machine, self.other_machine(words))
        self.says_on(self.number, "mend", _export.OtherMachine(int(words[0])))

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
            self.say("no fault can be done now")

    def bring_about(self, wanted: str, found: list[dict]) -> None:
        """Does one fault of the list: the one with this number, or with this step."""
        if wanted.isdigit():
            if not 0 < int(wanted) <= len(found):
                raise Refused(f"there is no fault {wanted}: `faults` lists {len(found)}")
            fault = found[int(wanted) - 1]
        else:
            # An unknown step is refused here, with what is wrong with it.
            about = self.world.describe(wanted)
            fault = next((f for f in found if f["step"] == wanted), None)
            if fault is None:
                raise Refused(f"not a fault that can be done now: {about}; `faults` lists them, and `do STEP` does any step")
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
            raise Refused("latency to which machine, and how long? As `latency 1 0.05`: 50 milliseconds each way")
        other = self.other_machine(words)
        seconds = float(words[1])
        self.world.set_latency(self.machine, other, seconds)
        self.says_on(self.number, "set_latency", _export.OtherMachine(other.number), seconds)

    def do_partition(self, words: list[str]) -> None:
        count = len(self.world.machines)
        if not words:
            raise Refused("partition which machines? Groups of numbers, as `partition 0,1 2`")
        for word in words:
            if not re.fullmatch(r"\d+(,\d+)*", word):
                raise Refused(f"{word} is not a group of machines: numbers with commas between them, as `0,1`")
        groups = [[int(n) for n in word.split(",")] for word in words]
        named = [n for group in groups for n in group]
        if absent := [n for n in named if n >= count]:
            raise Refused(f"there is no machine {absent[0]}: the machines are 0 to {count - 1}")
        if twice := [n for n in named if named.count(n) > 1]:
            raise Refused(f"machine {twice[0]} is in two groups")
        steps = self.world._native.partition(groups)
        if not steps:
            raise Refused("there is only one machine" if count == 1 else "no link to cut: these groups are apart already")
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

    def do_rot(self, words: list[str]) -> None:
        if len(words) not in (2, 3) or not all(w.isdigit() for w in words[1:]):
            raise Refused("rot which byte? A file, a byte and perhaps a bit, as `rot /tmp/state 0 7`")
        at, bit = int(words[1]), int(words[2]) if words[2:] else 0
        self.machine.flip_bit(words[0], at, bit)
        self.says_on(self.number, "flip_bit", words[0], at, bit)
        self.say(f"bit {bit} of byte {at} of {words[0]} is flipped")

    def do_collect(self, words: list[str]) -> None:
        p = self.process_named([])
        p.collect(soft=words == ["soft"])
        self.says_on((self.number, p.number), "collect", *([True] if words == ["soft"] else []))

    def do_back(self, words: list[str]) -> None:
        n = int(words[0]) if words else 1
        if not self.undo:
            raise Refused("nothing to go back over: this is where the session began")
        if not 0 < n <= len(self.undo):
            raise Refused(f"only {len(self.undo)} available to go back over")
        self.back_to(self.undo[-n])
        del self.undo[-n:]
        self.show_place()

    def do_keep(self, words: list[str]) -> None:
        if words:
            self.kept[words[0]] = (self.state(), list(self.recorded), self.steps())
        for name, (_, _, steps) in self.kept.items() if not words else ():
            self.say(f"{name}: after {steps} steps")
        if not (words or self.kept):
            self.say("nothing is kept: `keep NAME` gives this moment a name")

    def do_restore(self, words: list[str]) -> None:
        if words[0] not in self.kept:
            raise Refused(f"nothing kept as {words[0]}{near(words[0], self.kept)}")
        state, done, _ = self.kept[words[0]]
        self.back_to(state)
        self.recorded = list(done)
        self.show_place()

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

    def do_record(self, words: list[str]) -> None:
        with open(words[0], "w", encoding="utf-8") as f:
            f.write("".join(f"{line}\n" for line in self.recorded))

    def do_test(self, words: list[str]) -> None:
        self.catch_up()
        if self.made is None:
            raise Refused("this session does not know what it began with")
        if self.world.script()[:len(self.before)] != self.before:
            raise Refused("this is before the moment that was saved: go forward to it first")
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
    #: What the debugger looks at, holds or stops at. `record` writes the command.
    SESSION = enum.auto()
    #: The world. `record` writes the command, and `back` goes back over it.
    WORLD = enum.auto()
    #: The world, and what `record` writes. `back` goes back over it.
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
    # where it stands
    "threads": Command(Debugger.do_threads, short=("t",)),
    "thread": Command(Debugger.do_thread, Effect.SESSION),
    "where": Command(Debugger.do_where, short=("w", "bt")),
    "up": Command(Debugger.do_up),
    "down": Command(Debugger.do_down),
    "list": Command(Debugger.do_list, short=("l",)),
    "locals": Command(Debugger.do_locals),
    "print": Command(Debugger.do_print, short=("p",)),
    "set": Command(Debugger.do_set, Effect.WORLD),
    "views": Command(Debugger.do_views),
    "gcroot": Command(Debugger.do_gcroot),
    "why": Command(Debugger.do_why),
    "look": Command(Debugger.do_look),
    "state": Command(Debugger.do_state),
    # what changed
    "changes": Command(Debugger.do_changes),
    "who": Command(Debugger.do_who),
    "born": Command(Debugger.do_born),
    "references": Command(Debugger.do_references, short=("refs",)),
    "traffic": Command(Debugger.do_traffic),
    "accesses": Command(Debugger.do_accesses),
    "conflicts": Command(Debugger.do_conflicts),
    "tag": Command(Debugger.do_tag, Effect.SESSION),
    "untag": Command(Debugger.do_untag, Effect.SESSION),
    "observe": Command(Debugger.do_observe, Effect.SESSION),
    # going on
    "step": Command(Debugger.do_step, Effect.WORLD, short=("s",)),
    "line": Command(Debugger.do_line, Effect.WORLD, short=("n", "next")),
    "into": Command(Debugger.do_into, Effect.WORLD, short=("i",)),
    "out": Command(Debugger.do_out, Effect.WORLD, short=("o", "finish")),
    "until": Command(Debugger.do_until, Effect.WORLD, short=("u",)),
    "go": Command(Debugger.do_go, Effect.WORLD, short=("g", "c")),
    "profile": Command(Debugger.do_profile, Effect.WORLD),
    "hold": Command(Debugger.do_hold, Effect.SESSION),
    "free": Command(Debugger.do_free, Effect.SESSION),
    "chaos": Command(Debugger.do_chaos, Effect.SESSION),
    "can": Command(Debugger.do_can),
    "do": Command(Debugger.do_do, Effect.WORLD),
    "drain": Command(Debugger.do_drain, Effect.WORLD),
    "settle": Command(Debugger.do_settle, Effect.WORLD),
    "fail": Command(Debugger.do_fail, Effect.WORLD),
    "delay": Command(Debugger.do_delay, Effect.WORLD),
    "type": Command(Debugger.do_type, Effect.WORLD),
    # what comes from outside
    "tick": Command(Debugger.do_tick, Effect.WORLD),
    "clock": Command(Debugger.do_clock, Effect.WORLD),
    "power": Command(Debugger.do_power, Effect.WORLD),
    "disk-space": Command(Debugger.do_disk_space, Effect.WORLD),
    "disk-latency": Command(Debugger.do_disk_latency, Effect.WORLD),
    "open-files": Command(Debugger.do_open_files, Effect.WORLD),
    "cut": Command(Debugger.do_cut, Effect.WORLD),
    "mend": Command(Debugger.do_mend, Effect.WORLD),
    "latency": Command(Debugger.do_latency, Effect.WORLD),
    "kill": Command(Debugger.do_kill, Effect.WORLD),
    "term": Command(Debugger.do_term, Effect.WORLD),
    "faults": Command(Debugger.do_faults, Effect.WORLD, shows_alone=True),
    "partition": Command(Debugger.do_partition, Effect.WORLD),
    "heal": Command(Debugger.do_heal, Effect.WORLD),
    "rot": Command(Debugger.do_rot, Effect.WORLD),
    "collect": Command(Debugger.do_collect, Effect.WORLD),
    # points
    "break": Command(Debugger.do_break, Effect.SESSION, short=("b",)),
    "watch": Command(Debugger.do_watch, Effect.SESSION),
    "catch": Command(Debugger.do_catch, Effect.SESSION),
    "delete": Command(Debugger.do_delete, Effect.SESSION),
    "begin": Command(Debugger.do_begin, Effect.WORLD),
    # there and back
    "rline": Command(Debugger.do_rline, Effect.WORLD, short=("rn", "reverse-next")),
    "rout": Command(Debugger.do_rout, Effect.WORLD, short=("ro", "reverse-finish")),
    "rstep": Command(Debugger.do_rstep, Effect.WORLD, short=("rs", "reverse-step")),
    "rgo": Command(Debugger.do_rgo, Effect.WORLD, short=("rc", "reverse-continue")),
    "replay-continue": Command(Debugger.do_replay_continue, Effect.WORLD),
    "replay-next": Command(Debugger.do_replay_next, Effect.WORLD),
    "replay-step": Command(Debugger.do_replay_step, Effect.WORLD),
    "replay-finish": Command(Debugger.do_replay_finish, Effect.WORLD),
    "back": Command(Debugger.do_back),
    "keep": Command(Debugger.do_keep),
    "restore": Command(Debugger.do_restore, Effect.HISTORY),
    "save": Command(Debugger.do_save),
    "load": Command(Debugger.do_load, Effect.HISTORY),
    "script": Command(Debugger.do_script),
    "record": Command(Debugger.do_record),
    "test": Command(Debugger.do_test),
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
    """The thread to look at in a saved world: one that is in the program's own code, rather than waiting in the JDK's."""
    def own(call: determino.Call) -> bool:
        return call.line is not None and not call.class_name.startswith(("java.", "jdk.", "sun."))

    there = [t for t in world.threads if not t.is_gone and t.calls]
    # Else a thread of a program, before one of a process that a script plays.
    first = next((t for t in world.threads if not world._native.is_scripted(t.who[:2])), world.threads[0])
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
        usage="determino [OPTION...] -cp CLASSPATH MAIN [ARGUMENT...]\n       determino [OPTION...] --load FILE\n"
              "       determino --attach PORT",
        description="A debugger for a Java program and the machine it is on. On a terminal it is one screen with a page for "
                    "each part of the machine; with --line, or without a terminal, it reads commands line by line.")
    p.add_argument("files", nargs="?", help="without -cp: directory of classes or JAR file")
    p.add_argument("main", nargs="?", default="", help="main class name")
    p.add_argument("arguments", nargs="*", help="arguments passed to main; after -cp MAIN, all that follows")
    p.add_argument("-cp", "-classpath", dest="path", metavar="CLASSPATH",
                   help=f"directories of classes and JAR files, separated by `{os.pathsep}`, as for `java`")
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
                   help="do not note who stores each value and where each object is made, which `who` and `born` tell")
    p.add_argument("--screen", action="store_true", help="the screen, which is also what a terminal gets without this option")
    p.add_argument("--line", action="store_true", help="the line debugger: commands at a prompt, or from standard input")
    p.add_argument("--commands", help="file of initial commands for the line debugger")
    p.add_argument("--print", action="store_true", help="print the screen as text after --keys, without a terminal")
    p.add_argument("--keys", default="", help="keys for --print, as in \"n n 3 down enter :look disk\"")
    p.add_argument("--size", default="120x40", metavar="WIDTHxHEIGHT", help="size of the screen for --print (default 120x40)")
    p.add_argument("--frames", action="store_true", help="with --print: the screen after each key, not only the last")
    p.add_argument("--jdb", action="store_true", help="use the JDK's jdb instead of the built-in debugger")
    p.add_argument("--listen", type=int, metavar="PORT",
                   help="listen on this port for a JDWP debugger (such as an IDE)")
    p.add_argument("--serve", type=int, metavar="PORT",
                   help="no screen here: listen on this port of this computer for one started with --attach, or for an "
                        "editor that speaks the Debug Adapter Protocol; 0 selects a free port")
    p.add_argument("--attach", metavar="[HOST:]PORT", help="the screen for a debugger that was started with --serve")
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
            p.error("--attach takes the program of the debugger that it attaches to: name none here")
        return attach(a)
    if not (a.load or a.files):
        p.error("a class path (-cp) or a saved world (--load) is required")
    print_any_letter()
    quirks = {q.removesuffix(":off"): not q.endswith(":off") for q in a.quirk}
    is_line = a.line or a.commands or a.jdb or a.listen is not None
    if a.serve is not None or a.screen or a.print or not is_line and sys.stdin.isatty() and sys.stdout.isatty():
        given = {"jdk": a.jdk, "args": a.arguments, "vmArgs": a.option, "seed": a.seed, "processors": a.processors, "bits": a.bits,
                 "gc": True if a.gc else None, "quirks": quirks, "classPathWithin": a.class_path, "ipv6": a.ipv6 or None,
                 "observe": not a.no_observe}
        launch = dict(mainClass=a.main, classPath=a.files or ".", sourcePaths=[a.source or "."], memory=a.memory, jvm=a.jvm,
                      session=a.load, **given)
        if a.serve is not None:
            return serve(a.serve, launch)
        return show(a, **launch)
    try:
        if a.load:
            world = World.load(a.load)
            made = _export.Made(a.load, is_saved=True)
        else:
            world = World()
            options = {"class_path": a.class_path, "memory": a.memory, "jdk": a.jdk, "options": a.option, "arguments": a.arguments,
                       "seed": a.seed, "processors": a.processors, "bits": a.bits, "jvm": a.jvm, "ipv6": a.ipv6,
                       "gc": True if a.gc else None, "quirks": quirks}
            usual = {"memory": "plain", "jvm": "hotspot"}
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

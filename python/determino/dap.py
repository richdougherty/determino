"""The Debug Adapter Protocol for a world: an editor such as VS Code debugs a Java program in it, and all there is besides.

`python3 -m determino.dap` speaks it at its input and output, or with one client on `--port N`."""
from __future__ import annotations

import argparse
import json
import os
import pathlib
import queue
import re
import socket
import sys
import threading
import zipfile
from typing import Any, BinaryIO, Callable, Iterable, Iterator, Optional

from . import Array, Call, NotModelled, NotReached, Object, Point, Thread, View, Views, World
from ._determino import lines_of
from .debugger import CHANGES, WORDS, Debugger, Refused, at_work

#: The world goes on for so many steps, and then it is looked whether the client wants something.
SLICE = 2_000_000
#: So many elements of an array are shown if the client doesn't ask for others.
SHOWN = 100

CAN = {
    "supportsConfigurationDoneRequest": True,
    "supportsStepBack": True,
    "supportsSetVariable": True,
    "supportsConditionalBreakpoints": True,
    "supportsHitConditionalBreakpoints": True,
    "supportsLogPoints": True,
    "supportsFunctionBreakpoints": True,
    "supportsDataBreakpoints": True,
    "supportsExceptionInfoRequest": True,
    "supportsEvaluateForHovers": True,
    "supportsSteppingGranularity": True,
    "supportsSingleThreadExecutionRequests": True,
    "supportsDelayedStackTraceLoading": True,
    "supportsBreakpointLocationsRequest": True,
    "supportsTerminateRequest": True,
    "exceptionBreakpointFilters": [
        {"filter": "uncaught", "label": "Uncaught exceptions", "default": True},
        {"filter": "caught", "label": "Caught exceptions", "default": False},
    ],
}


class Wire:
    """JSON messages, each after a header with its length."""

    def __init__(self, comes: BinaryIO, goes: BinaryIO):
        self._comes, self._goes, self._number = comes, goes, 0

    def __iter__(self) -> Iterator[dict]:
        while True:
            length = None
            while line := self._comes.readline().strip():
                name, _, value = line.decode("ascii").partition(":")
                if name.lower() == "content-length":
                    length = int(value)
            if length is None:
                return
            body = self._comes.read(length)
            if len(body) < length:
                return
            yield json.loads(body)

    def says(self, kind: str, **what: Any) -> None:
        self._number += 1
        body = json.dumps({"seq": self._number, "type": kind, **what}).encode()
        self._goes.write(b"Content-Length: %d\r\n\r\n" % len(body) + body)
        self._goes.flush()


class Sources:
    """What a program's class files say about its sources: which files, and which of their lines have code."""

    def __init__(self, files: str, roots: Iterable[str]):
        self.roots = [pathlib.Path(r) for r in roots]
        #: By the source file with the directories of its package.
        self.lines: dict[str, set[int]] = {}
        for bytes in self._classes(files):
            try:
                name, source, lines = lines_of(bytes)
            except NotModelled:
                continue
            if source:
                package = name.rpartition("/")[0]
                self.lines.setdefault(f"{package}/{source}" if package else source, set()).update(lines)

    @staticmethod
    def _classes(files: str) -> Iterator[bytes]:
        for part in filter(None, files.split(os.pathsep)):
            path = pathlib.Path(part)
            if path.is_dir():
                for f in sorted(path.rglob("*.class")):
                    yield f.read_bytes()
                jars = sorted(path.rglob("*.jar"))
            else:
                jars = [path]
            for jar in jars:
                with zipfile.ZipFile(jar) as z:
                    for name in z.namelist():
                        if name.endswith(".class"):
                            yield z.read(name)

    def named(self, path: str) -> Optional[str]:
        """The program's name for a client's file: the longest name that the path ends with."""
        path = path.replace("\\", "/")
        found = [name for name in self.lines if path == name or path.endswith("/" + name)]
        return max(found, key=len, default=None)

    def line(self, name: str, line: int) -> Optional[int]:
        """This line, or the next that has code."""
        return min((n for n in self.lines.get(name, ()) if n >= line), default=None)

    def path(self, name: str) -> Optional[str]:
        return next((str(r / name) for r in self.roots if (r / name).is_file()), None)


class Break:
    """A place where the program is to stop, if what goes with it holds."""

    def __init__(self, id: int, point: Point, reason: str, told: dict):
        self.id, self.point, self.reason = id, point, reason
        self.condition, self.hits = told.get("condition"), told.get("hitCondition")
        self.log = told.get("logMessage")
        self.came = 0


class Failed(Exception):
    """What the client asked for cannot be done. The client is told so."""


class Adapter:
    """One client, and the program that it debugs."""

    def __init__(self, wire: Wire):
        self.wire = wire
        self.asked: queue.Queue[Optional[dict]] = queue.Queue()
        self.later: list[dict] = []
        self.world = World()
        self.debugger: Optional[Debugger] = None
        self.sources = Sources("", [])
        self.breaks: dict[str, list[Break]] = {}
        self.filters: set[str] = set()
        self.ids = 0
        self.threads: list[tuple[int, int, int]] = []
        self.known: set[int] = set()
        self.printed: dict[int, int] = {}
        # What the client has numbers for, until the program goes on.
        self.frames: list[tuple[Thread, int]] = []
        self.places: dict[tuple[int, str], str] = {}
        self.shown: list[tuple[Callable[..., list[dict]], Optional[Callable[[str, object], None]]]] = []
        # The call that was looked at last: what is typed as a value is one of it.
        self.looked: tuple[Optional[Thread], int] = None, 0
        self.is_configured = self.is_launched = self.is_over = False
        self.stops_first = self.stops_last = False
        self.main: Optional[str] = None
        self.is_loaded = False
        self.goes_on: Optional[Callable[[], None]] = None

    # The conversation

    def runs(self) -> None:
        def reads() -> None:
            for message in self.wire:
                self.asked.put(message)
            self.asked.put(None)

        threading.Thread(target=reads, daemon=True).start()
        while not self.is_over:
            message = self.later.pop(0) if self.later else self.asked.get()
            if message is None:
                return
            self.answers(message)
            while self.goes_on:
                goes, self.goes_on = self.goes_on, None
                try:
                    goes()
                except (NotModelled, NotReached, ValueError) as e:
                    self.event("output", category="important", output=f"{e}\n")
                    self.stopped("exception", self.world.threads[0], description="determino cannot continue", text=str(e))

    def answers(self, message: dict) -> None:
        if message.get("type") != "request":
            return
        name = message["command"]
        about = {"request_seq": message["seq"], "command": name}
        does = getattr(self, "on_" + re.sub("[A-Z]", lambda c: "_" + c[0].lower(), name), None)
        try:
            if does is None:
                raise Failed(f"{name} not found here")
            body = does(message.get("arguments") or {})
        except NotModelled as e:
            self.fails(about, f"not modelled: {e}")
        except (Failed, Refused, NotReached, ValueError, TypeError, OverflowError, IndexError, KeyError, OSError) as e:
            self.fails(about, str(e))
        else:
            self.wire.says("response", success=True, **about, **({"body": body} if body is not None else {}))
        if name == "initialize":
            self.event("initialized")

    def fails(self, about: dict, why: str) -> None:
        self.wire.says("response", success=False, message=why, body={"error": {"id": 1, "format": why, "showUser": True}},
                       **about)

    def event(self, name: str, **body: Any) -> None:
        self.wire.says("event", event=name, **({"body": body} if body else {}))

    # Beginning and end

    def on_initialize(self, asked: dict) -> dict:
        self.client = asked
        return CAN

    def on_launch(self, asked: dict) -> None:
        files = asked.get("classPath") or asked.get("files") or "."
        files = files if isinstance(files, str) else os.pathsep.join(files)
        roots = asked.get("sourcePaths") or [asked["cwd"] if "cwd" in asked else "."]
        self.sources = Sources(files, [*roots, *files.split(os.pathsep)])
        session = asked.get("session")
        if session:
            self.world = World.load(session)
            # Of a program that has ended nothing stands anywhere: to the last thing that one of its threads did.
            if not self.world.threads and not self.world.back_to(Point("text", "")):
                raise Failed("no threads remain in this session, and there is no history to step back through")
        else:
            names = {"memory": "memory", "jdk": "jdk", "arguments": "args", "options": "vmArgs", "environment": "env",
                     "seed": "seed", "processors": "processors", "bits": "bits", "jvm": "jvm", "gc": "gc", "disk": "disk",
                     "quirks": "quirks"}
            given = {ours: asked[theirs] for ours, theirs in names.items() if asked.get(theirs) is not None}
            for words in ("arguments", "options"):
                if isinstance(given.get(words), str):
                    given[words] = given[words].split()
            self.world.java(files, asked.get("mainClass", ""), **given)
        self.debugger = Debugger(self.world, None, self.prints)
        self.main = asked.get("mainClass")
        self.stops_first, self.stops_last = bool(asked.get("stopOnEntry")), bool(asked.get("stopAtEnd"))
        self.number(self.world.threads[0])
        self.is_loaded = bool(session)
        self.is_launched = True
        # Breakpoints that came before are put to the class files now.
        self.begins()

    def on_configuration_done(self, _: dict) -> None:
        self.is_configured = True
        self.begins()

    def begins(self) -> None:
        if not (self.is_launched and self.is_configured):
            return
        for all in self.breaks.values():
            for b in all:
                if b.reason == "breakpoint":
                    self.event("breakpoint", reason="changed", breakpoint=self.placed(b))
        if self.is_loaded:
            self.goes_on = self.stays
        elif self.stops_first:
            self.goes_on = self.enters
        else:
            self.goes_on = lambda: self.goes()

    def stays(self) -> None:
        """Where the session was saved, with a thread that is in the program's own code, if one is."""
        self.stopped("entry", at_work(self.world), description="At saved state")

    def enters(self) -> None:
        """To where the program itself begins, if that is known."""
        main = self.world.threads[0]
        if self.main:
            self.world._runs([([main.who], Point("method", f"{self.main}.main"))], max_steps=100 * SLICE)
        self.stopped("entry", main)

    def on_disconnect(self, _: dict) -> None:
        self.is_over = True

    def on_terminate(self, _: dict) -> None:
        self.goes_on = lambda: self.event("terminated")

    # Where it is to stop

    def on_set_breakpoints(self, asked: dict) -> dict:
        path = asked["source"].get("path") or asked["source"].get("name", "")
        self.breaks[path] = [self.breaks_at("breakpoint", Point("source", path, b["line"]), b)
                             for b in asked.get("breakpoints", [])]
        return {"breakpoints": [self.placed(b) for b in self.breaks[path]]}

    def placed(self, b: Break) -> dict:
        """A line of the client's file is mapped to one of the program's, once the program is known."""
        _, path, line = b.point.words
        name = path if path in self.sources.lines else self.sources.named(path)
        there = name and self.sources.line(name, int(line))
        if not there:
            why = "no program class has code from here on" if self.is_launched else "the program has not started yet"
            return {"id": b.id, "verified": False, "message": why, "line": int(line)}
        b.point = Point("source", name, there)
        return {"id": b.id, "verified": True, "line": there}

    def on_breakpoint_locations(self, asked: dict) -> dict:
        name = self.sources.named(asked["source"].get("path", ""))
        lines = self.sources.lines.get(name or "", ())
        last = asked.get("endLine", asked["line"])
        return {"breakpoints": [{"line": n} for n in sorted(lines) if asked["line"] <= n <= last]}

    def on_set_function_breakpoints(self, asked: dict) -> dict:
        return self.sets("function breakpoint", [(Point("method", b["name"]), b) for b in asked["breakpoints"]])

    def on_set_data_breakpoints(self, asked: dict) -> dict:
        kinds = {"read": ["load"], "write": ["store", "swap"], "readWrite": [""]}
        return self.sets("data breakpoint", [(Point("place", b["dataId"], kinds[b.get("accessType", "write")][0]), b)
                                             for b in asked["breakpoints"]])

    def on_data_breakpoint_info(self, asked: dict) -> dict:
        name = asked["name"]
        of = self.places.get((asked.get("variablesReference"), name)) if asked.get("variablesReference") else None
        if of is None and re.fullmatch(r"[\w.$]+\.\w+", name):
            of = name
        if of is None:
            return {"dataId": None, "description": f"{name} isn't a field: only its own thread sees it"}
        return {"dataId": of, "description": of, "accessTypes": ["read", "write", "readWrite"]}

    def on_set_exception_breakpoints(self, asked: dict) -> dict:
        self.filters = set(asked.get("filters", []))
        return {}

    def sets(self, reason: str, all: list[tuple[Point, dict]]) -> dict:
        self.breaks[reason] = [self.breaks_at(reason, point, told) for point, told in all]
        return {"breakpoints": [{"id": b.id, "verified": True} for b in self.breaks[reason]]}

    def breaks_at(self, reason: str, point: Point, told: dict) -> Break:
        self.ids += 1
        return Break(self.ids, point, reason, told)

    # Going on

    def on_continue(self, asked: dict) -> dict:
        only = self.only(asked)
        self.goes_on = lambda: self.goes(only=only)
        return {"allThreadsContinued": not only}

    def on_next(self, asked: dict) -> None:
        self.steps(asked, lambda t: Point("next", len(t.calls), t.calls[0].line or 0))

    def on_step_in(self, asked: dict) -> None:
        self.steps(asked, lambda t: Point("into", len(t.calls), t.calls[0].line or 0))

    def on_step_out(self, asked: dict) -> None:
        self.steps(asked, lambda t: Point("next", len(t.calls) - 1, 0))

    def steps(self, asked: dict, to: Callable[[Thread], Point]) -> None:
        t, only = self.thread(asked["threadId"]), self.only(asked)
        if asked.get("granularity") == "instruction":
            t.step()
            self.goes_on = lambda: self.stopped("step", t)
        else:
            point = to(t)
            self.goes_on = lambda: self.goes(t, point, only)

    def on_step_back(self, asked: dict) -> None:
        t = self.thread(asked["threadId"])
        t.back_a_step() if asked.get("granularity") == "instruction" else t.back_a_line()
        self.goes_on = lambda: self.is_back("step", t)

    def on_reverse_continue(self, _: dict) -> None:
        self.goes_on = self.goes_back

    def goes_back(self) -> None:
        """To the last time that it came to a breakpoint, or else to the beginning."""
        breaks = [b for all in self.breaks.values() for b in all if not b.log]
        points = [b.point for b in breaks] + ([Point("throws")] if self.filters else [])
        while t := self.world.back_to(*points) if points else None:
            for b in breaks:
                # How often it came by isn't counted backwards.
                if t.is_at(b.point) and (not b.condition or self.holds(b.condition, t)):
                    return self.is_back(b.reason, t, hitBreakpointIds=[b.id])
            if self.is_a_throw(t):
                return self.is_back("exception", t)
        while self.world.undo():
            pass
        self.is_back("entry", self.world.threads[0], description="At the beginning")

    def is_back(self, reason: str, t: Thread, **more: Any) -> None:
        """What was printed since remains on the client's console, and is printed again when it comes to that."""
        self.forgets()
        self.printed = {m.number: len(m.console) for m in self.world.machines}
        self.stopped(reason, t, **more)

    def is_a_throw(self, t: Thread) -> bool:
        """One that the client wants to see."""
        if not (self.filters and t.is_at(Point("throws")) and t.calls and t.calls[0].class_name):
            return False
        found = self.world._w.throws(t.who)
        return bool(found) and ("caught" if found[1] else "uncaught") in self.filters

    def only(self, asked: dict) -> list[Thread]:
        return [self.thread(asked["threadId"])] if asked.get("singleThread") else []

    def on_pause(self, _: dict) -> None:
        if self.world.threads:
            self.goes_on = lambda: self.stopped("pause", self.world.threads[0])

    def goes(self, stepping: Optional[Thread] = None, to: Optional[Point] = None, only: Iterable[Thread] = ()) -> None:
        """Until there is something to tell the client, which can ask in between."""
        self.forgets()
        only, first = list(only), True
        while True:
            # The client can set others while the program goes on.
            breaks = [b for all in self.breaks.values() for b in all]
            points: list[tuple[list, Point]] = [([], b.point) for b in breaks]
            if self.filters:
                points.append(([], Point("throws")))
            if stepping and to:
                points.append(([stepping.who], to))
            if first:
                self.leaves(points, only)
            first = False
            # A held thread can still be told to go alone.
            ended = self.world._runs(points, sorted(self.debugger.still) if only else self.debugger.all_held, only, max_steps=SLICE)
            self.tells()
            if ended.thread:
                why = self.reason(ended.thread, points, breaks, stepping)
                if why:
                    return self.stopped(why[0], ended.thread, **why[1])
                ended.thread.step()
            elif ended.reason != "limit":
                return self.ends()
            elif self.is_wanted():
                return None

    def leaves(self, points: list, only: list[Thread]) -> None:
        """Whoever was stopped somewhere goes on from there first."""
        held = {t.who for t in only}
        for t in self.world.threads:
            mine = [p for who, p in points if not who or t.who in who]
            if (t.who in held if held else t.who not in self.debugger.held) and t.can_go and mine and t.is_at(*mine):
                t.step()

    def is_wanted(self) -> bool:
        """What the client asks meanwhile. True: the program is to stand still."""
        while not self.asked.empty():
            message = self.asked.get()
            if message is None or message.get("command") in ("disconnect", "terminate"):
                self.later.append(message)
                return True
            self.answers(message)
            if message.get("command") == "pause":
                return True
            self.goes_on = None
        return False

    def reason(self, t: Thread, points: list, breaks: list[Break], stepping: Optional[Thread]) -> Optional[tuple[str, dict]]:
        """Why it stops here; None if it doesn't after all."""
        hit = []
        for b in (b for b in breaks if t.is_at(b.point)):
            b.came += 1
            if (b.condition and not self.holds(b.condition, t)) or (b.hits and not is_count(b.hits, b.came)):
                continue
            if b.log:
                words = re.sub(r"\{([^}]*)\}", lambda m: self.text(self.value(m[1], t, 0)), b.log)
                self.event("output", category="console", output=words + "\n")
                continue
            hit.append(b)
        if hit:
            return hit[0].reason, {"hitBreakpointIds": [b.id for b in hit]}
        if self.is_a_throw(t):
            return "exception", {"text": self.text(t.process.object_at(self.world._w.throws(t.who)[0]))}
        if stepping and t == stepping and t.is_at(points[-1][1]):
            return "step", {}
        return None

    def holds(self, condition: str, t: Thread) -> bool:
        m = re.fullmatch(r"(.+?)\s*(==|!=|<=|>=|<|>)\s*(.+)", condition)
        try:
            if not m:
                return self.value(condition, t, 0) is True
            a, b = self.value(m[1], t, 0), self.value(m[3], t, 0)
            return {"==": lambda: a == b, "!=": lambda: a != b, "<=": lambda: a <= b, ">=": lambda: a >= b,
                    "<": lambda: a < b, ">": lambda: a > b}[m[2]]()
        except (Refused, ValueError, KeyError, IndexError, AttributeError, TypeError) as e:
            self.event("output", category="important", output=f"the condition {condition}: {e}\n")
            return True

    def stopped(self, reason: str, t: Thread, **more: Any) -> None:
        self.tells()
        self.event("stopped", reason=reason, threadId=self.number(t), allThreadsStopped=True, **more)

    def ends(self) -> None:
        """Nothing more can happen: the program has ended, or all of it waits forever."""
        waits = [t for t in self.world.threads if t.process.status is None and t.calls]
        if waits and self.world.machines[0].status is None:
            return self.stopped("pause", waits[0], description="Nothing more can happen",
                                text="No thread can go on, and there is nothing that they wait for")
        status = self.world.machines[0].status
        if self.stops_last:
            # The first thread is gone, but the client needs one to go back from.
            return self.stopped("pause", self.thread(1), description="The program has ended",
                                text=f"It ended with {status or 0}. One can still go back")
        self.event("exited", exitCode=status or 0)
        self.event("terminated")

    def tells(self) -> None:
        """What was printed, and which threads came and went."""
        for m in self.world.machines:
            text, before = m.console, self.printed.get(m.number, 0)
            if len(text) > before:
                self.event("output", category="stdout", output=text[before:])
            self.printed[m.number] = len(text)
        now = {self.number(t) for t in self.world.threads}
        for reason, of in (("started", now - self.known), ("exited", self.known - now)):
            for n in sorted(of):
                self.event("thread", reason=reason, threadId=n)
        self.known = now

    def prints(self, words: str) -> None:
        self.event("output", category="console", output=words + "\n")

    # What there is

    def number(self, t: Thread) -> int:
        if t.who not in self.threads:
            self.threads.append(t.who)
        return self.threads.index(t.who) + 1

    def thread(self, number: int) -> Thread:
        if not 0 < number <= len(self.threads):
            raise Failed(f"there is no thread {number}")
        return Thread(self.world, self.threads[number - 1])

    def on_threads(self, _: dict) -> dict:
        many = len(self.world.machines) > 1
        there = self.world.threads or [self.thread(1)]
        return {"threads": [{"id": self.number(t), "name": (f"{t.machine.number}: " if many else "") + (t.name or repr(t))}
                            for t in there]}

    def on_stack_trace(self, asked: dict) -> dict:
        t = self.thread(asked["threadId"])
        calls = [(i, c) for i, c in enumerate(t.calls) if c.class_name]
        first = asked.get("startFrame", 0)
        told = []
        for i, c in calls[first:first + (asked.get("levels") or len(calls))]:
            self.frames.append((t, i))
            frame = {"id": len(self.frames), "name": f"{c.class_name}.{c.method}", "line": c.line or 0, "column": 0}
            path = c.source and self.sources.path(c.source)
            if path:
                frame["source"] = {"name": pathlib.Path(path).name, "path": path}
            else:
                # Of the JDK or of a library: there is nothing to open.
                frame["presentationHint"] = "subtle"
            told.append(frame)
        return {"stackFrames": told, "totalFrames": len(calls)}

    def frame(self, id: Optional[int]) -> tuple[Thread, int]:
        if id is None:
            return self.world.threads[0], 0
        if not 0 < id <= len(self.frames):
            raise Failed("the program has advanced since then")
        return self.frames[id - 1]

    def on_scopes(self, asked: dict) -> dict:
        t, i = self.looked = self.frame(asked["frameId"])
        c = t.calls[i]

        def locals() -> list[dict]:
            # As they are now: one may have been given another value.
            if c.names_and_slots:
                return [self.variable(name, v) for name, v in t.calls[i].values.items()]
            return [self.variable(f"#{n}", v) for n, v in enumerate(c.locals)]

        def statics() -> list[dict]:
            return [self.variable(name, v, f"{c.class_name}.{name}") for name, v in t.process.static_fields(c.class_name).items()]

        def static(name: str, v: object) -> None:
            t.process.change(f"{c.class_name}.{name}", v)

        scopes = [{"name": "Locals", "presentationHint": "locals", "variablesReference": self.opens(locals, c.change), "expensive": False}]
        if t.process.static_fields(c.class_name):
            scopes.append({"name": "Static fields", "variablesReference": self.opens(statics, static), "expensive": False})
        scopes.append({"name": "Memory, as each thread has it", "variablesReference": self.opens(lambda: self.views(t, c)),
                       "expensive": True})
        return {"scopes": scopes}

    def views(self, t: Thread, c: Call) -> list[dict]:
        """The fields of the object that a call is of, and its class's static ones: each opens to the threads."""
        this = c.values.get("this")
        all = [(name, t.process.views(this, name)) for name in this._fields()] if isinstance(this, Object) else []
        all += [(name, t.process.views(f"{c.class_name}.{name}")) for name in t.process.static_fields(c.class_name)]

        def threads(v: Views) -> Callable[[], list[dict]]:
            return lambda: [self.plain(o.thread.name or repr(o.thread), self.seen(o)) for o in v.threads]

        # Those first that not all threads have alike.
        all.sort(key=lambda a: not is_split(a[1]))
        return [{**self.plain(name, self.text(v.in_memory) + (" in memory, but not for all" if is_split(v) else "")),
                 "variablesReference": self.opens(threads(v))} for name, v in all]

    @staticmethod
    def plain(name: str, value: str) -> dict:
        return {"name": name, "value": value, "variablesReference": 0, "place": None}

    def seen(self, v: View) -> str:
        may = " or ".join(map(self.text, v.may_load)) or "nothing until its own stores are known"
        own = ", ".join("not known yet" if o is None else self.text(o) for o in v.on_its_way)
        return may + (f"; on its way: {own}" if own else "")

    def opens(self, all: Callable[..., list[dict]], change: Optional[Callable[[str, object], None]] = None) -> int:
        """A list that is shown when it is opened, and how one of its variables gets another value."""
        self.shown.append((all, change))
        return len(self.shown)

    def variable(self, name: str, v: object, place: Optional[str] = None) -> dict:
        told = {"name": name, "value": self.text(v), "evaluateName": name, "variablesReference": 0, "place": place}
        if isinstance(v, Array):
            told["variablesReference"], told["indexedVariables"] = self.opens(self.elements(v), self.part(v)), len(v)
            told["type"] = v._class
        elif isinstance(v, Object):
            told["variablesReference"], told["type"] = self.opens(self.fields(v), self.part(v)), v._class
        return told

    @staticmethod
    def part(o: Object) -> Callable[[str, object], None]:
        return lambda name, v: o._process.change(o, name.strip("[]"), v)

    def fields(self, o: Object) -> Callable[..., list[dict]]:
        return lambda: [self.variable(name, v, f"{o._class}@{o._at}.{name}") for name, v in o._fields().items()]

    def elements(self, a: Array) -> Callable[..., list[dict]]:
        def some(start: int = 0, count: int = 0) -> list[dict]:
            return [self.variable(f"[{start + n}]", v) for n, v in enumerate(a[start:start + (count or SHOWN)])]
        return some

    def on_variables(self, asked: dict) -> dict:
        of = asked["variablesReference"]
        if not 0 < of <= len(self.shown):
            raise Failed("the program has advanced since then")
        some = {k: asked[k] for k in ("start", "count") if asked.get(k)}
        all = self.shown[of - 1][0](**some)
        for v in all:
            if place := v.pop("place"):
                self.places[of, v["name"]] = place
        return {"variables": all}

    def on_set_variable(self, asked: dict) -> dict:
        of, name = asked["variablesReference"], asked["name"]
        if not 0 < of <= len(self.shown):
            raise Failed("the program has advanced since then")
        all, change = self.shown[of - 1]
        if change is None:
            raise Failed("this only shows per-thread values; modify the field itself")
        t, call = self.looked
        change(name, self.value(asked["value"], t or self.world.threads[0], call))
        n = re.fullmatch(r"\[(\d+)\]", name)
        told = next(v for v in (all(start=int(n[1]), count=1) if n else all()) if v["name"] == name)
        return {k: v for k, v in told.items() if k in ("value", "type", "variablesReference", "indexedVariables")}

    @staticmethod
    def text(v: object) -> str:
        if isinstance(v, bool) or v is None:
            return {True: "true", False: "false", None: "null"}[v]
        if isinstance(v, str):
            return json.dumps(v, ensure_ascii=False)
        if isinstance(v, Array):
            return f"{v._class.removesuffix('[]')}[{len(v)}]"
        return f"{v._class}@{v._at}" if isinstance(v, Object) else str(v)

    def value(self, words: str, t: Thread, call: int) -> object:
        words = words.strip()
        d = self.debugger
        if d is None:
            raise Failed("the program has not started yet")
        d.who, d.number, d.call = t.who, t.who[0], call
        first = re.match(r"\w+", words)
        calls = t.calls
        if first and calls and first[0] in calls[call].values:
            found = calls[call].values[first[0]]
            return found if first[0] == words else d.within(found, words[len(first[0]):])
        return d.given(words)

    def on_evaluate(self, asked: dict) -> dict:
        t, call = self.frame(asked.get("frameId"))
        words = asked["expression"].strip()
        name = words.split()[0] if words else ""
        name = WORDS.get(name, name)
        is_command = hasattr(Debugger, f"do_{name.replace('break', 'break_')}")
        if asked.get("context") == "repl" and is_command and name not in (t.calls[call].raw_locals if t.calls else {}):
            return self.commands(words, name, t, call)
        told = self.variable("", self.value(words, t, call))
        return {"result": told["value"], **{k: v for k, v in told.items() if k in ("type", "variablesReference", "indexedVariables")}}

    def commands(self, words: str, name: str, t: Thread, call: int) -> dict:
        """One of determino's own debugger commands."""
        d = self.debugger
        said: list[str] = []
        d.who, d.number, d.call, d.say = t.who, t.who[0], call, said.append
        try:
            d.command(words)
        finally:
            d.say = self.prints
        if name in CHANGES:
            self.world = d.world
            self.forgets()
            self.goes_on = lambda: self.stopped("step", d.thread if not d.thread.is_gone else self.world.threads[0])
        return {"result": "\n".join(said), "variablesReference": 0}

    def on_exception_info(self, asked: dict) -> dict:
        t = self.thread(asked["threadId"])
        found = self.world._w.throws(t.who)
        if not found:
            raise Failed("the thread is not about to throw an exception")
        e = t.process.object_at(found[0])
        return {"exceptionId": e._class, "description": str(e._fields().get("detailMessage") or ""),
                "breakMode": "always" if found[1] else "unhandled"}

    def on_source(self, _: dict) -> None:
        raise Failed("no source code available")

    def forgets(self) -> None:
        """What was shown is no longer so."""
        self.frames, self.shown, self.places = [], [], {}


def is_split(v: Views) -> bool:
    """Whether some thread has it other than memory does."""
    return any(o.on_its_way or o.may_load != [v.in_memory] for o in v.threads)


def is_count(wanted: str, came: int) -> bool:
    """`5`: from the fifth time on; `% 5`: each fifth; or with a comparison, as `== 5`."""
    m = re.fullmatch(r"\s*(==|>=|>|<=|<|%)?\s*(\d+)\s*", wanted)
    if not m:
        return True
    n = int(m[2])
    return {"==": came == n, ">": came > n, "<=": came <= n, "<": came < n, "%": n and came % n == 0}.get(m[1], came >= n)


def main(args: Optional[list[str]] = None) -> int:
    p = argparse.ArgumentParser(prog="determino-dap", description="Debug Adapter Protocol server for a Java program in a world.")
    p.add_argument("--port", type=int, help="listen on this port for one client; otherwise use stdin and stdout")
    a = p.parse_args(args)
    if a.port is None:
        wire = Wire(sys.stdin.buffer, sys.stdout.buffer)
        # Nothing else may get between the messages.
        sys.stdout = sys.stderr
        Adapter(wire).runs()
        # A thread still reads the input, and holds its lock: Python's own way out would abort at that.
        os._exit(0)
    with socket.create_server(("127.0.0.1", a.port)) as s:
        print(f"Listening at {s.getsockname()[1]}", flush=True)
        client, _ = s.accept()
        with client, client.makefile("rb") as comes, client.makefile("wb") as goes:
            Adapter(Wire(comes, goes)).runs()
    return 0


if __name__ == "__main__":
    sys.exit(main())

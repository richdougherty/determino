"""The Debug Adapter Protocol for a world: an editor such as VS Code debugs a Java program in it, and all there is besides.

`python3 -m determino.dap` speaks it at its input and output, or with one client on `--port N`. `serve` keeps one program
for clients that come one after the other, which is `python3 -m determino --serve PORT`. The requests are listed in
`docs/reference/debug-protocol.md`."""
from __future__ import annotations

import argparse
import difflib
import itertools
import json
import os
import pathlib
import queue
import re
import socket
import sys
import threading
from typing import Any, BinaryIO, Callable, Iterable, Iterator, Optional, Union

from . import Array, Call, NativeMemoryError, NotModelled, NotReached, Object, Point, Thread, View, Views, World, address, class_name, fields
from ._export import Made
from ._points import typed
from ._conditions import holds, message, text, value
from ._expressions import Refused
from ._reached import is_jdk_class
from ._sources import Sources
from .debugger import COMMANDS, MAX_UNDO, Debugger, Effect, at_work, effect_of, full_name, leaves, name_of, overrides, position

#: The world goes on for so many steps, and then it is looked whether the client wants something.
SLICE = 2_000_000
#: So many elements of an array are shown if the client doesn't ask for others.
SHOWN = 100
#: What a client can ask before there is a program.
BEFORE_LAUNCH = {"initialize", "launch", "attach", "configurationDone", "disconnect", "terminate", "setBreakpoints",
                 "setFunctionBreakpoints", "setDataBreakpoints", "setExceptionBreakpoints", "breakpointLocations"}
#: And while the program runs: nothing that moves it, and nothing that the next step would make untrue.
WHILE_RUNNING = {"pause", "threads", "source", "evaluate", "setBreakpoints", "setFunctionBreakpoints", "setDataBreakpoints",
                 "setExceptionBreakpoints", "breakpointLocations"}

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
    """JSON messages, each after a header with its length. A `ValueError` says what is wrong with one: where the next one begins
    isn't known then."""

    def __init__(self, reader: BinaryIO, writer: BinaryIO):
        self._reader, self._writer, self._number = reader, writer, 0

    def __iter__(self) -> Iterator[dict]:
        while True:
            length = None
            while line := self._reader.readline().strip():
                name, _, value = line.partition(b":")
                if name.lower() == b"content-length":
                    if not value.strip().isdigit():
                        raise ValueError(f"malformed message: {line!r}")
                    length = int(value)
            if length is None:
                return
            body = self._reader.read(length)
            if len(body) < length:
                return
            try:
                message = json.loads(body)
            except ValueError as e:
                raise ValueError(f"malformed message: {e}") from None
            if not isinstance(message, dict):
                raise ValueError("malformed message: not an object")
            yield message

    def send(self, kind: str, **what: Any) -> None:
        self._number += 1
        body = json.dumps({"seq": self._number, "type": kind, **what}).encode()
        self._writer.write(b"Content-Length: %d\r\n\r\n" % len(body) + body)
        self._writer.flush()


class Break:
    """A place where the program is to stop, if what goes with it holds."""

    def __init__(self, number: int, point: Point, reason: str, asked: dict):
        self.id, self.point, self.reason = number, point, reason
        self.condition, self.hits = asked.get("condition"), asked.get("hitCondition")
        self.log = asked.get("logMessage")
        self.count = 0


class Failed(Exception):
    """What the client asked for cannot be done. The client is told so."""


class Adapter:
    """One client, and the program that it debugs."""

    def __init__(self, wire: Optional[Wire], program: Optional[dict] = None):
        """`program` is what `launch` takes: with it, a client that sends `attach` gets this program."""
        self.program = program
        self.world = World()
        self.debugger: Optional[Debugger] = None
        self.sources = Sources("", [])
        self.ids = 0
        self.threads: list[tuple[int, int, int]] = []
        self.numbers: dict[tuple[int, int, int], int] = {}
        self.main: Optional[str] = None
        #: The client wants the program ended, not only to leave it.
        self.is_ended = False
        self.meet(wire)

    def meet(self, wire: Optional[Wire]) -> None:
        """A client comes: what the one before it set and was told is forgotten, and the program is as it was left."""
        self.wire = wire
        self.asked: queue.Queue[Union[dict, Exception, None]] = queue.Queue()
        self.later: list[Union[dict, Exception, None]] = []
        self.breaks: dict[str, list[Break]] = {}
        self.filters: set[str] = set()
        self.known: set[int] = set()
        self.printed: dict[int, int] = {}
        # What the client has numbers for, until the program goes on. No number comes twice: a request that was sent before the
        # program went on must not find something else.
        self.references = itertools.count(1)
        self.frames: dict[int, tuple[Thread, int]] = {}
        self.places: dict[tuple[int, str], str] = {}
        self.shown: dict[int, tuple[Callable[..., list[dict]], Optional[Callable[[str, object], None]]]] = {}
        # The call that was looked at last: what is typed as a value is one of it.
        self.looked: tuple[Optional[Thread], int] = None, 0
        # The thread that the client stopped at or chose last: what is asked without a frame is about it.
        self.chosen: Optional[tuple[int, int, int]] = None
        self.is_configured = self.is_launched = self.is_over = False
        self.stops_first = self.stops_last = False
        self.is_loaded = self.is_resumed = False
        self.next_action: Optional[Callable[[], None]] = None

    # The conversation

    def run(self) -> None:
        # Its own names for the two: the next client has others, and this one's end is not the next one's.
        wire, asked = self.wire, self.asked

        def read() -> None:
            # However it ends, whoever waits for a message is told.
            end: Optional[Exception] = None
            try:
                for message in wire:
                    asked.put(message)
            except ValueError as e:
                end = e
            except OSError:
                pass
            finally:
                asked.put(end)

        threading.Thread(target=read, daemon=True).start()
        while not self.is_over:
            message = self.later.pop(0) if self.later else self.asked.get()
            if message is None:
                return
            if isinstance(message, Exception):
                return self.says(str(message))
            self.answer(message)
            while self.next_action:
                action, self.next_action = self.next_action, None
                try:
                    action()
                except (OSError, KeyboardInterrupt, SystemExit):
                    raise
                # An internal error of determino's is no `Exception`.
                except BaseException as e:
                    why = reason_of(e)
                    self.says(why)
                    t = next(iter(self.world.threads), None) or self.thread(1)
                    self.stopped("exception", t, description="determino cannot continue", text=why)

    def answer(self, message: dict, is_running: bool = False) -> None:
        if message.get("type") != "request":
            return
        name, arguments = message.get("command"), message.get("arguments") or {}
        about = {"request_seq": message.get("seq", 0), "command": name}
        try:
            if not isinstance(name, str) or "seq" not in message or not isinstance(arguments, dict):
                raise Failed("a request needs a seq, a command, and an object as its arguments")
            handler = getattr(self, "on_" + re.sub("[A-Z]", lambda c: "_" + c[0].lower(), name), None)
            if handler is None:
                raise Failed(f"unknown request: {name}")
            if not self.is_launched and name not in BEFORE_LAUNCH:
                raise Failed("the program has not started yet")
            if is_running and (name not in WHILE_RUNNING or name == "evaluate" and self.moves(arguments)):
                raise Failed("the program is running: send pause first")
            body = handler(arguments)
        except (KeyboardInterrupt, SystemExit):
            raise
        # One request that goes wrong ends neither the client's session nor the program that is kept for the next client.
        except BaseException as e:
            self.refuse(about, reason_of(e))
        else:
            self.wire.send("response", success=True, **about, **({"body": body} if body is not None else {}))
        if name == "initialize":
            self.event("initialized")

    def refuse(self, about: dict, why: str) -> None:
        self.wire.send("response", success=False, message=why, body={"error": {"id": 1, "format": why, "showUser": True}},
                       **about)

    def event(self, name: str, **body: Any) -> None:
        self.wire.send("event", event=name, **({"body": body} if body else {}))

    # Beginning and end

    def on_initialize(self, asked: dict) -> dict:
        self.client = asked
        return CAN

    def on_launch(self, asked: dict) -> None:
        files = asked.get("classPath") or asked.get("files") or "."
        files = files if isinstance(files, str) else os.pathsep.join(files)
        main, setup = asked.get("mainClass", ""), asked.get("worldFile")
        names = {"memory": "memory", "jdk": "jdk", "arguments": "args", "options": "vmArgs", "environment": "env",
                 "seed": "seed", "processors": "processors", "user": "user", "working_directory": "workingDirectory", "bits": "bits", "jvm": "jvm", "gc": "gc", "disk": "disk",
                 "quirks": "quirks", "class_path": "classPathWithin", "ipv6": "ipv6"}
        given = {ours: asked[theirs] for ours, theirs in names.items() if asked.get(theirs) is not None}
        for words in ("arguments", "options"):
            if isinstance(given.get(words), str):
                given[words] = given[words].split()
        if setup:
            over = {**given, **({"main": main} if main else {})}
            over.pop("class_path", None)
            overridden, main, path = self.world._add_from_file(setup, over)
            files, note = os.pathsep.join(path), overrides(setup, overridden)
            if note:
                self.print(note)
        roots = asked.get("sourcePaths") or [asked["cwd"] if "cwd" in asked else "."]
        self.sources = Sources(files, [*roots, *files.split(os.pathsep)])
        session = asked.get("session")
        if session:
            self.world = World.load(session)
            made = Made(session, is_saved=True)
            # Of a program that has ended nothing stands anywhere: to the last thing that one of its threads did.
            if not self.world.threads and not self.world.reverse_continue(Point("text", "")):
                raise Failed("no threads remain in this session, and there is no history to step back through")
        elif setup:
            made = Made(setup, options=over, is_setup=True)
        else:
            self.world.java(files, main, **given)
            made = Made(files, main, given)
        self.debugger = Debugger(self.world, None, self.print, made, observes=asked.get("observe") is not False)
        self.main = main or None
        self.stops_first, self.stops_last = bool(asked.get("stopOnEntry")), bool(asked.get("stopAtEnd"))
        self.number(self.world.threads[0])
        self.is_loaded = bool(session)
        self.is_launched = True
        # Breakpoints that came before are put to the class files now.
        self.start_if_ready()

    def on_attach(self, asked: dict) -> None:
        """The client takes the program that this debugger was started with: from its beginning, or where the client
        before left it."""
        if self.debugger is None:
            if self.program is None:
                raise Failed("this debugger was started without a program: send launch")
            return self.on_launch({"stopOnEntry": True, **self.program, **asked})
        self.stops_first, self.stops_last = True, bool(asked.get("stopAtEnd"))
        self.is_launched = self.is_resumed = True
        self.start_if_ready()

    def on_configuration_done(self, _: dict) -> None:
        self.is_configured = True
        self.start_if_ready()

    def start_if_ready(self) -> None:
        if not (self.is_launched and self.is_configured):
            return
        for breaks in self.breaks.values():
            for b in breaks:
                if b.reason == "breakpoint":
                    self.event("breakpoint", reason="changed", breakpoint=self.placed(b))
        if self.is_resumed:
            self.next_action = self.stop_where_left
        elif self.is_loaded:
            self.next_action = self.stop_where_saved
        elif self.stops_first:
            self.next_action = self.stop_at_main
        else:
            self.next_action = lambda: self.resume()

    def stop_where_saved(self) -> None:
        """Where the session was saved, with a thread that is in the program's own code, if one is."""
        where = "At saved state"
        self.stopped("entry", at_work(self.world), description=where)

    def stop_where_left(self) -> None:
        """Where the client before left the program, with the thread that it looked at."""
        t = self.debugger.thread
        t = t if not t.is_gone else next(iter(self.world.threads), None)
        self.stopped("entry", t, description="Attached") if t else self.stopped_for_good()

    def stop_at_main(self) -> None:
        """To where the program itself begins, if that is known."""
        main = self.world.threads[0]
        if self.main:
            self.world._run_to([([main.who], Point("method", f"{self.main}.main"))], max_steps=100 * SLICE)
        self.stopped("entry", main)

    def on_disconnect(self, asked: dict) -> None:
        self.is_over = True
        self.is_ended = self.is_ended or bool(asked.get("terminateDebuggee"))

    def on_terminate(self, _: dict) -> None:
        self.is_ended = True
        self.next_action = lambda: self.event("terminated")

    # Where it is to stop

    def on_set_breakpoints(self, asked: dict) -> dict:
        path = asked["source"].get("path") or asked["source"].get("name", "")
        self.breaks[path] = [self.new_break("breakpoint", Point("source", path, b["line"]), b)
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
        return self.set_breaks("function breakpoint", [(Point("method", b["name"]), b) for b in asked["breakpoints"]])

    def on_set_data_breakpoints(self, asked: dict) -> dict:
        kinds = {"read": ["load"], "write": ["store", "swap"], "readWrite": [""]}
        breaks, told = [], []
        for b in asked["breakpoints"]:
            points = [Point("place", b["dataId"], kind) for kind in kinds[b.get("accessType", "write")]]
            if self.debugger:
                self.debugger.names.check(self.frame(None)[0].process, points[0])
            # One breakpoint for the client, whichever kind of write it is.
            first = self.new_break("data breakpoint", points[0], b)
            breaks += [first, *(Break(first.id, p, first.reason, b) for p in points[1:])]
            told.append({"id": first.id, "verified": True})
        self.breaks["data breakpoint"] = breaks
        return {"breakpoints": told}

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

    def set_breaks(self, reason: str, wanted: list[tuple[Point, dict]]) -> dict:
        self.breaks[reason] = [self.new_break(reason, point, asked) for point, asked in wanted]
        return {"breakpoints": [{"id": b.id, "verified": True} for b in self.breaks[reason]]}

    def new_break(self, reason: str, point: Point, asked: dict) -> Break:
        self.ids += 1
        return Break(self.ids, point, reason, asked)

    # Going on

    def remember(self, t: Optional[Thread] = None) -> None:
        """The debugger's `undo` returns to this moment, as it does to the one before each of its own commands."""
        d = self.debugger
        if t is not None and not t.is_gone:
            d.who, d.number, d.call = t.who, t.who[0], 0
        d.undo.append(d.state())
        del d.undo[:-MAX_UNDO]

    def on_continue(self, asked: dict) -> dict:
        self.remember(self.thread(asked["threadId"]) if asked.get("threadId") else None)
        only = self.only(asked)
        self.next_action = lambda: self.resume(only=only)
        return {"allThreadsContinued": not only}

    def on_next(self, asked: dict) -> None:
        self.step(asked, lambda t: Point("next", len(t.calls), t.calls[0].line or 0), self.is_unseen(self.thread(asked["threadId"])))

    def on_step_in(self, asked: dict) -> None:
        self.step(asked, into, True)

    def on_step_out(self, asked: dict) -> None:
        self.step(asked, lambda t: Point("next", len(t.calls) - 1, 0))

    def step(self, asked: dict, to: Callable[[Thread], Point], passes: bool = False) -> None:
        """One step, or to a point that follows from where the thread stands. With `passes`, it goes on from there
        while it is in code of the JDK or of the JVM that there is no source for, to the next line of the program's own."""
        t, only = self.thread(asked["threadId"]), self.only(asked)
        self.remember(t)
        if asked.get("granularity") == "instruction":
            self.or_forget(t.step)
            self.next_action = lambda: self.stopped("step", t)
            return
        if not t.calls:
            # A thread that has not begun is in no line yet: it begins, and goes on to its first line.
            self.or_forget(t.step)
            passes = True
        point = into(t) if passes and t.calls else to(t) if t.calls else None
        origin = line_of(t) if passes and t.calls else None
        self.next_action = (lambda: self.resume(t, point, only, passes, origin)) if point else lambda: self.stopped("step", t)

    def is_unseen(self, t: Thread) -> bool:
        """Whether a thread stands in code that a step passes over: of the JDK or the JVM, with no source to show."""
        calls = [] if t.is_gone else t.calls
        if not calls:
            return False
        is_jdks = not calls[0].class_name or is_jdk_class(calls[0].class_name)
        return is_jdks and not self.sources.path_of(calls[0])

    def or_forget(self, does: Callable[[], object]) -> None:
        """Does it. If it is refused, nothing has moved, and there is nothing more to go back over than before."""
        try:
            does()
        except Exception:
            self.debugger.undo.pop()
            raise

    def on_step_back(self, asked: dict) -> None:
        t = self.thread(asked["threadId"])
        self.remember(t)
        self.or_forget(t.reverse_step if asked.get("granularity") == "instruction" else t.reverse_next_line)
        self.next_action = lambda: self.stopped_earlier("step", t)

    def on_reverse_continue(self, _: dict) -> None:
        self.remember()
        self.next_action = self.reverse

    def reverse(self) -> None:
        """To the last time that it came to a breakpoint, or else to the beginning."""
        breaks = [b for some in self.breaks.values() for b in some if not b.log]
        own = [p for p in self.debugger.points if p not in self.debugger.logs]
        points = [b.point for b in breaks] + own + ([Point("throws")] if self.filters or self.debugger.catches else [])
        while t := self.world.reverse_continue(*points) if points else None:
            for b in breaks:
                # How often it came by isn't counted backwards.
                if t.is_at(b.point) and (not b.condition or self.holds(b.condition, t)):
                    return self.stopped_earlier(b.reason, t, hitBreakpointIds=[b.id])
            if self.debugger.stops_at(t, own):
                return self.stopped_earlier("breakpoint", t)
            if self.is_a_throw(t):
                return self.stopped_earlier("exception", t)
        while self.world.undo():
            pass
        if self.stops_first and self.main and not self.is_loaded:
            # Where the session began: before the program's own first line, not before the JVM's first step.
            self.world._run_to([([self.world.threads[0].who], Point("method", f"{self.main}.main"))], max_steps=100 * SLICE)
        self.stopped_earlier("entry", self.world.threads[0], description="At the beginning")

    def stopped_earlier(self, reason: str, t: Thread, **more: Any) -> None:
        """What was printed since remains on the client's console, and is printed again when it comes to that."""
        self.forget()
        self.printed = {m.number: len(m.console) for m in self.world.machines}
        self.stopped(reason, t, **more)

    def is_a_throw(self, t: Thread) -> bool:
        """One that the client wants to see."""
        if not ((self.filters or self.debugger.catches) and t.is_at(Point("throws")) and t.calls and t.calls[0].class_name):
            return False
        found = self.world._native.throws(t.who)
        return bool(found) and (("caught" if found[1] else "uncaught") in self.filters or (bool(self.debugger.catches) and t.is_at(*self.debugger.caught())))

    def only(self, asked: dict) -> list[Thread]:
        return [self.thread(asked["threadId"])] if asked.get("singleThread") else []

    def on_pause(self, _: dict) -> None:
        if self.world.threads:
            self.next_action = lambda: self.stopped("pause", self.world.threads[0], description="Paused")

    def resume(self, stepping: Optional[Thread] = None, to: Optional[Point] = None, only: Iterable[Thread] = (),
               passes: bool = False, origin: Optional[tuple] = None) -> None:
        """Until there is something to tell the client, which can ask in between. With `passes`, a step that ends in
        code of the JDK or of the JVM that there is no source for goes on into the next line, until it is in the
        program's own; and so does one that has come back to the line that it began in, `origin`."""
        self.forget()
        only, first = list(only), True
        # Those that stand at a point and were told of: each with where it stands, and it counts again once it has left.
        waits: list[tuple[Thread, Optional[tuple]]] = []
        while True:
            # The client can set others while the program goes on.
            breaks = [b for some in self.breaks.values() for b in some]
            points: list[tuple[list, Point]] = [([], b.point) for b in breaks]
            # Those of the debugger's own commands `break`, `watch` and `catch`.
            own = list(self.debugger.points)
            points += [([], p) for p in own]
            if self.filters or self.debugger.catches:
                points.append(([], Point("throws")))
            if stepping and to:
                points.append(([stepping.who], to))
            if first:
                waits = self.leave_points(points, only)
            first = False
            waits = [(t, at) for t, at in waits if not t.is_gone and position(t) == at]
            # A held thread can still be told to go alone.
            ended = self.world._run_to(points, sorted(self.debugger.held_parts) if only else self.debugger.all_held, only,
                                       max_steps=SLICE, past=[t for t, _ in waits])
            self.report_changes()
            if ended.thread:
                why = self.reason(ended.thread, points, breaks, stepping, own)
                if why and why[0] == "step" and passes and (self.is_unseen(ended.thread) or line_of(ended.thread) == origin):
                    to = into(ended.thread)
                elif why:
                    return self.stopped(why[0], ended.thread, **why[1])
                if not leaves(ended.thread, [p for who, p in points if not who or ended.thread.who in who]):
                    waits.append((ended.thread, position(ended.thread)))
            elif ended.reason not in ("limit", "scripted"):
                if stepping and stepping.is_gone and self.world.stop_reason().kind == "goes":
                    # The thread that was stepped has ended, and the others stood still for it.
                    return self.stopped("pause", self.world.threads[0], description="The thread has ended")
                return self.stopped_for_good()
            elif self.answer_waiting():
                return None

    def leave_points(self, points: list, only: list[Thread]) -> list[tuple[Thread, Optional[tuple]]]:
        """Whoever was stopped somewhere goes on from there first. Returns those that still stand there, each with where:
        they have been told of already."""
        waits = []
        held = {t.who for t in only}
        for t in self.world.threads:
            mine = [p for who, p in points if not who or t.who in who]
            if (t.who in held if held else t.who not in self.debugger.held) and mine and t.is_at(*mine):
                if not leaves(t, mine):
                    waits.append((t, position(t)))
        return waits

    def answer_waiting(self) -> bool:
        """What the client asks meanwhile. True: the program is to stand still."""
        while not self.asked.empty():
            message = self.asked.get()
            if not isinstance(message, dict) or message.get("command") in ("disconnect", "terminate"):
                self.later.append(message)
                return True
            self.answer(message, is_running=True)
            if message.get("command") == "pause":
                return True
            self.next_action = None
        return False

    def reason(self, t: Thread, points: list, breaks: list[Break], stepping: Optional[Thread],
               own: Iterable[Point] = ()) -> Optional[tuple[str, dict]]:
        """Why it stops here; None if it doesn't after all."""
        hit = []
        for b in (b for b in breaks if t.is_at(b.point)):
            b.count += 1
            if (b.condition and not self.holds(b.condition, t)) or (b.hits and not is_count(b.hits, b.count)):
                continue
            if b.log:
                self.says(message(b.log, t), "console")
                continue
            hit.append(b)
        if hit:
            return hit[0].reason, {"hitBreakpointIds": [b.id for b in hit]}
        if at := self.debugger.stops_at(t, own, lambda line: self.says(line, "console")):
            return "breakpoint", {"text": typed(at)}
        if self.is_a_throw(t):
            return "exception", {"text": self.text(t.process.object_at(self.world._native.throws(t.who)[0]))}
        if stepping and t == stepping and t.is_at(points[-1][1]):
            return "step", {}
        return None

    def holds(self, condition: str, t: Thread) -> bool:
        return holds(condition, t, self.says)

    def says(self, line: str, category: str = "important") -> None:
        self.event("output", category=category, output=line + "\n")

    def stopped(self, reason: str, t: Thread, **more: Any) -> None:
        self.report_changes()
        self.chosen = t.who
        self.event("stopped", reason=reason, threadId=self.number(t), allThreadsStopped=True, **more)

    def stopped_for_good(self) -> None:
        """No more steps possible: the program has ended, or all of it waits forever."""
        waits = [t for t in self.world.threads if t.process.status is None and t.calls]
        if waits and self.world.machines[0].status is None:
            rest = self.world.stop_reason()
            # A thread of a deadlock, if it is one.
            first = next((t for t in waits if t in rest.threads), waits[0])
            why = str(rest).split("\n")[0] if rest.kind != "goes" else "the threads that can go are held"
            return self.stopped("pause", first, description="No more steps possible", text=why)
        status = self.world.machines[0].status
        if self.stops_last:
            # The first thread is gone, but the client needs one to go back from.
            return self.stopped("pause", self.thread(1), description="The program has ended",
                                text=f"It exited with {status or 0}. One can still go back")
        self.event("exited", exitCode=status or 0)
        self.event("terminated")

    def report_changes(self) -> None:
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

    def print(self, words: str) -> None:
        self.event("output", category="console", output=words + "\n")

    # What there is

    def number(self, t: Thread) -> int:
        if t.who not in self.numbers:
            self.threads.append(t.who)
            self.numbers[t.who] = len(self.threads)
        return self.numbers[t.who]

    def thread(self, number: int) -> Thread:
        if not 0 < number <= len(self.threads):
            raise Failed(f"there is no thread {number}")
        return Thread(self.world, self.threads[number - 1])

    def on_threads(self, _: dict) -> dict:
        many = len(self.world.machines) > 1
        there = self.world.threads or [self.thread(1)]
        return {"threads": [{"id": self.number(t), "name": (f"{t.machine.number}: " if many else "") + (name_of(t) or repr(t)),
                             "machine": t.machine.number, "who": "/".join(map(str, t.who))} for t in there]}

    def on_stack_trace(self, asked: dict) -> dict:
        t = self.thread(asked["threadId"])
        calls = [(i, c) for i, c in enumerate(t.calls) if c.class_name]
        first = asked.get("startFrame", 0)
        found = []
        for i, c in calls[first:first + (asked.get("levels") or len(calls))]:
            number = next(self.references)
            self.frames[number] = t, i
            frame = {"id": number, "name": f"{c.class_name}.{c.method}", "line": c.line or 0, "column": 0}
            path = self.sources.path_of(c)
            if path:
                frame["source"] = {"name": pathlib.Path(path).name, "path": path}
            else:
                # Of the JDK or of a library: there is nothing to open.
                frame["presentationHint"] = "subtle"
            found.append(frame)
        return {"stackFrames": found, "totalFrames": len(calls)}

    def frame(self, number: Optional[int]) -> tuple[Thread, int]:
        if number is None:
            # The one that the client stopped at or chose. At the end there is none left, and some commands need none.
            chosen = Thread(self.world, self.chosen) if self.chosen else None
            if chosen is not None and not chosen.is_gone:
                return chosen, 0
            return next(iter(self.world.threads), None) or self.debugger.thread, 0
        if number not in self.frames:
            raise Failed("the program has advanced since then")
        return self.frames[number]

    def on_scopes(self, asked: dict) -> dict:
        t, i = self.looked = self.frame(asked["frameId"])
        self.chosen = t.who
        c = t.calls[i]

        def local_variables() -> list[dict]:
            # As they are now: one may have been given another value.
            was = self.earlier_call(t, i)
            if c.names_and_slots:
                before = {name: self.text(v) for name, v in was.values.items()} if was else None
                # In the order of their slots, which is that of the source: arguments first.
                slots = dict(c.names_and_slots)
                now = sorted(t.calls[i].values.items(), key=lambda named: slots[named[0]])
                return [self.variable(name, v, was=before) for name, v in now]
            before = {f"#{n}": self.text(v) for n, v in enumerate(was.locals)} if was else None
            return [self.variable(f"#{n}", v, was=before) for n, v in enumerate(c.locals)]

        def static_fields() -> list[dict]:
            before = self.earlier_statics(t, c.class_name)
            return [self.variable(name, v, f"{c.class_name}.{name}", before)
                    for name, v in t.process.static_fields(c.class_name).items()]

        def set_static(name: str, v: object) -> None:
            t.process.change(f"{c.class_name}.{name}", v)

        scopes = [{"name": "Locals", "presentationHint": "locals", "variablesReference": self.new_list(local_variables, c.change), "expensive": False}]
        if t.process.static_fields(c.class_name):
            scopes.append({"name": "Static fields", "variablesReference": self.new_list(static_fields, set_static), "expensive": False})
        scopes.append({"name": "Memory, as each thread has it", "variablesReference": self.new_list(lambda: self.views(t, c)),
                       "expensive": True})
        return {"scopes": scopes}

    def views(self, t: Thread, c: Call) -> list[dict]:
        """The fields of the object that a call is of, and its class's static ones: each opens to the threads."""
        this = c.values.get("this")
        found = [(name, t.process.views(this, name)) for name in fields(this)] if isinstance(this, Object) else []
        own = len(found)
        found += [(name, t.process.views(f"{c.class_name}.{name}")) for name in t.process.static_fields(c.class_name)]
        # What each was before the last move, as far as it was there.
        before = [self.earlier_fields(t, this)] * own + [self.earlier_statics(t, c.class_name)] * (len(found) - own)
        differs = {id(v) for (name, v), was in zip(found, before) if was is not None and was.get(name, self.text(v.in_memory)) != self.text(v.in_memory)}

        def threads(v: Views) -> Callable[[], list[dict]]:
            return lambda: [self.plain(o.thread.name or repr(o.thread), self.seen(o)) for o in v.threads]

        # Those first that not all threads have alike.
        found.sort(key=lambda f: not is_split(f[1]))
        return [{**self.plain(name, self.text(v.in_memory) + (" in memory, but not for all" if is_split(v) else "")),
                 "variablesReference": self.new_list(threads(v)), "changed": id(v) in differs} for name, v in found]

    def earlier_thread(self, t: Thread) -> Optional[Thread]:
        """The thread in the world before the last move, if it was there."""
        before = self.debugger.earlier() if self.debugger else None
        was = Thread(before, t.who) if before else None
        return None if was is None or was.is_gone else was

    def earlier_call(self, t: Thread, i: int) -> Optional[Call]:
        """The call that a thread is in as it was before the last move: one of the same method, as deep in the stack."""
        was, now = self.earlier_thread(t), t.calls
        calls = was.calls if was else []
        at = len(calls) - (len(now) - i)
        if not 0 <= at < len(calls):
            return None
        same = all(getattr(calls[at], k) == getattr(now[i], k) for k in ("class_name", "method", "descriptor"))
        return calls[at] if same else None

    def earlier_statics(self, t: Thread, name: str) -> Optional[dict[str, str]]:
        """A class's static fields as text, as they were before the last move."""
        was = self.earlier_thread(t)
        return {k: self.text(v) for k, v in was.process.static_fields(name).items()} if was else None

    def earlier_fields(self, t: Thread, o: object) -> Optional[dict[str, str]]:
        """An object's fields as text, as they were before the last move; None if it was not there."""
        was = self.earlier_thread(t)
        if was is None or not isinstance(o, Object):
            return None
        try:
            then = was.process.object_at(address(o))
        except ValueError:
            return None
        if not isinstance(then, Object) or class_name(then) != class_name(o):
            return None
        return {k: self.text(v) for k, v in fields(then).items()}

    def plain(self, name: str, value: str) -> dict:
        return {"name": name, "value": self.named(value), "variablesReference": 0, "place": None}

    def named(self, text: str) -> str:
        """The text with the tags that the debugger's `tag` gave to the objects in it."""
        return self.debugger.named(text, self.chosen[:2] if self.chosen else None) if self.debugger else text

    def seen(self, v: View) -> str:
        may = " or ".join(map(self.text, v.may_load)) or "nothing until its own stores are known"
        own = ", ".join("not known yet" if o is None else self.text(o) for o in v.pending_stores)
        return may + (f"; on its way: {own}" if own else "")

    def new_list(self, contents: Callable[..., list[dict]], change: Optional[Callable[[str, object], None]] = None) -> int:
        """A list that is shown when it is opened, and how one of its variables gets another value."""
        number = next(self.references)
        self.shown[number] = contents, change
        return number

    def variable(self, name: str, v: object, place: Optional[str] = None, was: Optional[dict[str, str]] = None) -> dict:
        """`was` has the values as text that the variables of this list had before the last move: one that differs is
        `changed`."""
        shown = {"name": name, "value": self.named(self.text(v)), "evaluateName": name, "variablesReference": 0, "place": place}
        if was is not None and was.get(name) != self.text(v):
            shown["changed"] = True
        if isinstance(v, Array):
            shown["variablesReference"], shown["indexedVariables"] = self.new_list(self.elements(v), self.part(v)), len(v)
            shown["type"] = class_name(v)
        elif isinstance(v, Object):
            shown["variablesReference"], shown["type"] = self.new_list(self.fields(v), self.part(v)), class_name(v)
        return shown

    @staticmethod
    def part(o: Object) -> Callable[[str, object], None]:
        return lambda name, v: o._process.change(o, name.strip("[]"), v)

    def fields(self, o: Object) -> Callable[..., list[dict]]:
        return lambda: [self.variable(name, v, f"{class_name(o)}@{address(o)}.{name}") for name, v in fields(o).items()]

    def elements(self, a: Array) -> Callable[..., list[dict]]:
        def some(start: int = 0, count: int = 0) -> list[dict]:
            return [self.variable(f"[{start + n}]", v) for n, v in enumerate(a[start:start + (count or SHOWN)])]
        return some

    def on_variables(self, asked: dict) -> dict:
        of = asked["variablesReference"]
        if of not in self.shown:
            raise Failed("the program has advanced since then")
        some = {k: asked[k] for k in ("start", "count") if asked.get(k)}
        found = self.shown[of][0](**some)
        for v in found:
            if place := v.pop("place"):
                self.places[of, v["name"]] = place
        return {"variables": found}

    def on_set_variable(self, asked: dict) -> dict:
        of, name = asked["variablesReference"], asked["name"]
        if of not in self.shown:
            raise Failed("the program has advanced since then")
        contents, change = self.shown[of]
        if change is None:
            raise Failed("this only shows per-thread values; modify the field itself")
        t, call = self.looked
        change(name, self.value(asked["value"], t or self.world.threads[0], call, is_kept=True))
        n = re.fullmatch(r"\[(\d+)\]", name)
        shown = next(v for v in (contents(start=int(n[1]), count=1) if n else contents()) if v["name"] == name)
        return {k: v for k, v in shown.items() if k in ("value", "type", "variablesReference", "indexedVariables")}

    text = staticmethod(text)

    def value(self, words: str, t: Thread, call: int, is_kept: bool = False) -> object:
        if self.debugger is None:
            raise Failed("the program has not started yet")
        return value(words, t, call, is_kept)

    def on_evaluate(self, asked: dict) -> dict:
        t, call = self.frame(asked.get("frameId"))
        words = asked["expression"].strip()
        name = full_name(words.split()[0]) if words else ""
        # A word that is a command and a local, such as `gc` or `who`, is the local if it is alone.
        is_local = " " not in words and words in (t.calls[call].raw_locals if t.calls else {})
        if asked.get("context") == "repl" and name in COMMANDS and not is_local:
            return self.do_command(words, name, t, call)
        try:
            shown = self.variable("", self.value(words, t, call))
        except Refused as e:
            # What was typed may have been meant as a command: more so if words follow it.
            found = difflib.get_close_matches(name, COMMANDS, n=3, cutoff=0.6) if asked.get("context") == "repl" else []
            if not found:
                raise
            unknown = f"unknown command {name!r}; near matches: {', '.join(found)}"
            raise Refused(f"{unknown}; as an expression: {e}" if " " in words else f"{e}; {unknown}") from None
        return {"result": shown["value"], **{k: v for k, v in shown.items() if k in ("type", "variablesReference", "indexedVariables")}}

    def moves(self, asked: dict) -> bool:
        """Whether what was typed is a command that moves the program or goes back in it."""
        words = str(asked.get("expression", "")).split()
        name = full_name(words[0]) if words else ""
        if asked.get("context") != "repl" or name not in COMMANDS:
            return False
        # `undo` changes nothing in a world: it takes up an earlier one.
        return name == "undo" or effect_of(COMMANDS[name], words[1:]) in (Effect.WORLD, Effect.HISTORY)

    def do_command(self, words: str, name: str, t: Thread, call: int) -> dict:
        """One of determino's own debugger commands."""
        d = self.debugger
        said = d.output_of(words, t, call)
        # `undo` changes nothing in a world: it takes up an earlier one.
        if effect_of(COMMANDS[name], words.split()[1:]) in (Effect.WORLD, Effect.HISTORY) or d.world is not self.world:
            self.world = d.world
            self.forget()

            def shows() -> None:
                t = d.thread if not d.thread.is_gone else next(iter(self.world.threads), None)
                self.stopped("step", t) if t else self.stopped_for_good()
            self.next_action = shows
        return {"result": said, "variablesReference": 0, "changed": self.next_action is not None}

    def on_exception_info(self, asked: dict) -> dict:
        t = self.thread(asked["threadId"])
        found = self.world._native.throws(t.who)
        if not found:
            raise Failed("the thread is not about to throw an exception")
        e = t.process.object_at(found[0])
        return {"exceptionId": class_name(e), "description": str(fields(e).get("detailMessage") or ""),
                "breakMode": "always" if found[1] else "unhandled"}

    def on_source(self, asked: dict) -> dict:
        """The text of one of the program's source files, for a client that can't read the file itself."""
        path = (asked.get("source") or {}).get("path") or ""
        name = self.sources.named(path)
        found = name and self.sources.path(name)
        if not found:
            raise Failed("no source code available")
        return {"content": pathlib.Path(found).read_text(encoding="utf-8", errors="replace"), "mimeType": "text/x-java"}

    def forget(self) -> None:
        """What was shown is no longer so."""
        self.frames, self.shown, self.places = {}, {}, {}


def reason_of(e: BaseException) -> str:
    """What a client is told of an error."""
    if isinstance(e, NotModelled):
        return f"not modelled: {e}"
    if isinstance(e, KeyError):
        return f"{e} is missing"
    if isinstance(e, (Failed, Refused, NativeMemoryError, NotReached, ValueError, TypeError, OverflowError, IndexError, OSError)):
        return str(e)
    return f"internal error: {type(e).__name__}: {e}"


def line_of(t: Thread) -> Optional[tuple]:
    """The line that a thread stands in: how many calls deep, and which line of which method."""
    calls = [] if t.is_gone else t.calls
    return (len(calls), calls[0].class_name, calls[0].method, calls[0].descriptor, calls[0].line) if calls else None


def into(t: Thread) -> Point:
    """Where a thread stands once it is in another line, of the method that it is in or of one that it calls."""
    return Point("into", len(t.calls), t.calls[0].line or 0)


def is_split(v: Views) -> bool:
    """Whether some thread has it other than memory does."""
    return any(o.pending_stores or o.may_load != [v.in_memory] for o in v.threads)


def is_count(wanted: str, count: int) -> bool:
    """`5`: from the fifth time on; `% 5`: each fifth; or with a comparison, as `== 5`."""
    m = re.fullmatch(r"\s*(==|>=|>|<=|<|%)?\s*(\d+)\s*", wanted)
    if not m:
        return True
    n = int(m[2])
    return {"==": count == n, ">": count > n, "<=": count <= n, "<": count < n, "%": n and count % n == 0}.get(m[1], count >= n)


def serve(port: int, program: dict, said: Callable[[str], None] = print) -> int:
    """Keeps one program for clients that come to this port one after the other and send `attach`. Who leaves with
    `disconnect` leaves the program as it is for the next; `terminate`, or `disconnect` with `terminateDebuggee`, ends
    it. The port is this computer's own: no other computer reaches it."""
    adapter = Adapter(None, program)
    with socket.create_server(("127.0.0.1", port)) as s:
        said(f"Listening at {s.getsockname()[1]}")
        while not adapter.is_ended:
            client, _ = s.accept()
            with client, client.makefile("rb") as reader, client.makefile("wb") as writer:
                adapter.meet(Wire(reader, writer))
                try:
                    adapter.run()
                except (OSError, ValueError):
                    # The client went away in the middle of an answer.
                    pass
    return 0


def main(args: Optional[list[str]] = None) -> int:
    p = argparse.ArgumentParser(prog="determino-dap", description="Debug Adapter Protocol server for a Java program in a world.")
    p.add_argument("--port", type=int, help="listen on this port for one client; otherwise use stdin and stdout")
    a = p.parse_args(args)
    if a.port is None:
        wire = Wire(sys.stdin.buffer, sys.stdout.buffer)
        # Nothing else may get between the messages.
        sys.stdout = sys.stderr
        Adapter(wire).run()
        # A thread still reads the input, and holds its lock: Python's own way out would abort at that.
        os._exit(0)
    with socket.create_server(("127.0.0.1", a.port)) as s:
        print(f"Listening at {s.getsockname()[1]}", flush=True)
        client, _ = s.accept()
        with client, client.makefile("rb") as reader, client.makefile("wb") as writer:
            Adapter(Wire(reader, writer)).run()
    return 0


if __name__ == "__main__":
    sys.exit(main())

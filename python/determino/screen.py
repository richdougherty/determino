"""The debugger in one terminal screen, in pages: the source with threads, stack, variables and memory; and a page each for
all threads, the steps that can happen next, memory, the heap, the compiler, the system, the disk, the network, the
clock, the classes, the console, and the world's whole state as a tree; a list of the moments that were kept; a list
of what the last move changed; and a list of the faults that can be done. A line that is not as it was before the last
move has a `*` before it.

Run with `python3 -m determino -cp classes Main`. `Screen` defines what is shown and what keys do without a terminal;
it sends requests as any editor does (`determino.client`), to a debugger in this process or, with `--attach`, in
another. `printed` gives the screen after some keys as plain text."""
from __future__ import annotations

import json
import pathlib
import re
import time
from typing import TYPE_CHECKING, Any, Callable, Iterable, Optional

from . import _state
from .client import Client, Refusal

if TYPE_CHECKING:
    from ._world import World

#: The pages in their order. The first ten have the keys 1 to 9 and 0.
PAGES = ("SOURCE", "THREADS", "STEPS", "MEMORY", "HEAP", "COMPILER", "OS", "DISK", "NETWORK", "STATE", "CLASSES", "CLOCK",
         "CONSOLE")
#: What a page shows of the current machine: headings, and under each a component as `info` gives it.
LOOKS = {
    "THREADS": (("LOCKS", "locks"), ("MACHINES", "machines")),
    "MEMORY": (("PROCESSORS", "processors"), ("PENDING STORES", "stores")),
    "HEAP": (("HEAP", "heap"), ("COLLECTABLE", "gone")),
    "COMPILER": (("COMPILER", "compiler"),),
    "OS": (("OS", "os"),),
    "DISK": (("UNSYNCED WRITES", "writes"), ("FILES", "disk")),
    "NETWORK": (("LINKS AND PACKETS", "links"), ("SOCKETS", "net")),
    "CLASSES": (("CLASSES", "jvm"),),
    "CLOCK": (("CLOCK", "clock"),),
    "CONSOLE": (("CONSOLE", "console"),),
}
#: Lines of a component that begin so are left out: another component of its page has what they say.
ELSEWHERE = {"net": ("cut from ", "travelling: ")}
#: What MEMORY shows besides, when the JDK's own is asked for.
ALL_MEMORY = ("ALL VALUES IN MEMORY", "memory")
#: A line of the heap's list of classes: objects, bytes and the class.
HEAP_CLASS = re.compile(r"\s*(\d+)\s+(\d+)\s+(\S.*)")
#: The pages where a line that is not as it was before the last move is marked.
MARKED = ("THREADS", "MEMORY", "HEAP", "OS", "DISK", "NETWORK", "CLOCK")
#: The keys that the last line names on each page, the commonest first: as many as fit, and then `? keys  q quit`.
GO_KEYS = "n,s,o,c,i go  N,I,C back  bksp undo  t thread  M machine  / find  : command"
PAGE_KEYS = {
    "SOURCE": "n next  s into  o out  c continue  i step  r to cursor  b break  N,I,C back  bksp undo  t thread  D changes  F faults  : command",
    "THREADS": f"enter select  {GO_KEYS}",
    "STEPS": f"enter execute step  {GO_KEYS}",
    "MEMORY": f"J JDK classes  {GO_KEYS}",
    "HEAP": f"enter objects, fields  esc back  {GO_KEYS}",
    "STATE": f"enter open, close  {GO_KEYS}",
    "SNAPSHOTS": "enter restore  K save snapshot  k, esc close",
    "CHANGES": f"enter show cause  J JDK classes  D, esc close  {GO_KEYS}",
    "FAULTS": f"enter inject fault  F, esc close  {GO_KEYS}",
    "HELP": "?, esc close",
}
#: The last words of that line, which are always there.
LAST_KEYS = "? keys  q quit"
HELP = """\
RUN          n  step over                 s  step into            o  step out
             i  execute one step          c  continue to a breakpoint or the end
             r  run to cursor (SOURCE)    p, esc  pause           a  current thread only: on, off
REVERSE      N  step back over            I  undo one step        C  reverse continue
             R  run back to cursor (SOURCE)   backspace, U  undo the last move or command
             K  save a snapshot           k  SNAPSHOTS: list them; enter restores one
VIEW         1-9, 0  pages SOURCE to STATE   tab, shift-tab  next, previous page   M  next machine
             t, T  next, previous thread     u, d  caller, callee     *  marks a changed line
             arrows, pgup, pgdn, home, end  move the cursor
             /TEXT  filter lines; on SOURCE and in lists, find the next match     / enter  clear
             enter  THREADS: select   STEPS: execute step   STATE: open, close
                    HEAP: a class's objects, then an object's fields; esc goes back
             D  CHANGES: what the last command changed; enter shows which thread did it
             J  show JDK classes: on, off (MEMORY, CHANGES)   m  show all fields beside the source
BREAKPOINTS  b  toggle at the cursor's line (SOURCE)    :break Till.pay    :break Till:15
             :watch [changes] Class.field    :catch [CLASS]    :delete N
FAULTS       F  FAULTS: list the faults that can be injected; enter injects one
             :partition 0,1 2   :heal   :flip-bit FILE BYTE   :tick SECONDS   :power-cycle   :kill
OTHER        :  enter a command, such as :print x  :last-write Till.balance  :stop-reason  :help
             ?  close this page           q  quit"""
#: The pages whose lines the cursor chooses from: there `/` goes to the next line with a text, and all lines stay.
JUMPS = ("SOURCE", "STATE", "STEPS", "THREADS", "SNAPSHOTS", "CHANGES", "FAULTS", "HELP")

#: The headings of the steps on the page STEPS, by what they are steps of.
STEP_PARTS = {"thread": "THREADS", "memory": "STORES  pending stores",
              "network": "NETWORK  packets and data in flight", "disk": "DISK  pending disk writes",
              "time": "TIME  to the next timeout", "other": "OTHER"}

#: The headings of the faults on the list FAULTS, by the part of the world that each is one of.
FAULT_PARTS = {"network": "NETWORK  packets, connections and links", "call": "CALL  a system call that fails or is cut short",
               "thread": "THREAD  spurious wakeup, failed call or allocation", "process": "PROCESS  signal or kill",
               "machine": "MACHINE  power failure"}

#: A line of the screen, in pieces, each with how it is to look.
Line = list[tuple[str, str]]
#: A line of a page, and how it is to look.
Row = tuple[str, str]
#: So many elements of a long list in the tree, and as many more each time more are asked for.
MOST = 100
#: How a line looks that is not as it was before the last move; a row's look ends with it.
CHANGED = "changed"


class Screen:
    """Manages what is shown and what keys do."""

    def __init__(self, client: Client, attaches: bool = False, **launch: Any):
        """With `attaches`, the program is the one that the client's debugger was started with, as it was left."""
        self.client = client
        self.breaks: dict[str, set[int]] = {}
        #: While it runs to the line of the cursor: the file and the breakpoints that it has but for this.
        self.temporary: Optional[tuple[str, set[int]]] = None
        self.console: list[str] = [""]
        self.is_running, self.is_over, self.is_alone, self.all_memory = True, False, False, False
        #: Whether MEMORY and CHANGES show the JDK's own classes too.
        self.shows_jdk = False
        #: While it runs: how many steps were done when it began, and how many by now.
        self.steps_before, self.progress = 0, 0
        #: The breakpoints of the debugger's own commands, by source file: the lines that they are at.
        self.points: dict[str, set[int]] = {}
        #: On HEAP: the class whose objects are listed, by machine, process and name; the objects that are open; the
        #: histogram's lines, and the line that the cursor was on there.
        self.heap_of: Optional[tuple[int, int, str]] = None
        self.heap_open: set[int] = set()
        self.heap_lines: list[str] = []
        self.heap_line = 0
        self.heap_wanted = ""
        self.why = "starting"
        #: What the last move did, if it was one step.
        self.did = ""
        #: What is being typed, a command or the text that a page's lines are to have, and which of the two.
        self.typed: Optional[str] = None
        self.finds = False
        #: Of a page: only the lines with this text are shown.
        self.wanted: dict[str, str] = {}
        self.threads: list[dict] = []
        #: Of each thread by its number what the table of threads shows, and how many steps were done so far.
        self.info: dict[int, dict] = {}
        self.steps_done = 0
        #: On THREADS: the thread of each line, and the one whose stack is shown.
        self.row_threads: list[Optional[int]] = []
        self.picked: Optional[int] = None
        #: On STEPS, SNAPSHOTS and CHANGES: the step, the name or the change of each line.
        self.row_steps: list[Optional[dict]] = []
        self.row_kept: list[Optional[str]] = []
        self.row_changes: list[dict] = []
        self.row_faults: list[Optional[dict]] = []
        self.changes_title = ""
        self.frames: list[dict] = []
        self.at, self.call = 0, 0
        self.locals: list[dict] = []
        self.memory: list[tuple[dict, list[dict]]] = []
        self.path: Optional[str] = None
        self.source: list[str] = []
        self.cursor = 1
        self.page, self.before = PAGES[0], PAGES[0]
        self.machine = 0
        self.machines: list[dict] = []
        #: Of each page but the first: its lines, the line that the cursor is on, and the first line shown.
        self.rows: dict[str, list[Row]] = {}
        self.lines: dict[str, int] = {}
        self.tops: dict[str, int] = {}
        self.steps: list[dict] = []
        #: Of the tree: the paths that are open, how many elements of a long one are shown, and what each line is.
        self.open: set[str] = set()
        self.limits: dict[str, int] = {}
        self.nodes: list[tuple[str, str]] = []
        client.request("initialize", adapterID="determino")
        client.request("attach" if attaches else "launch", stopOnEntry=True, stopAtEnd=True, **launch)
        client.request("setExceptionBreakpoints", filters=["uncaught"])
        client.request("configurationDone")
        self.wait()

    # What comes

    def wait(self, seconds: Optional[float] = None) -> None:
        """Reads events until the program stops, or for at most the given time."""
        end = None if seconds is None else time.monotonic() + seconds
        while self.is_running:
            found = self.client.event(None if end is None else max(end - time.monotonic(), 0))
            if not found:
                break
            name, body = found
            if name == "output":
                first, *more = body["output"].split("\n")
                self.console[-1] += first
                self.console += more
            elif name == "worldProgress":
                self.progress = body["steps"]
            elif name == "stopped":
                self.is_running = False
                self.why = body.get("description") or body["reason"]
                if body.get("text"):
                    # Why nothing more can happen says that too.
                    self.why = body["text"] if self.why == "No more steps possible" else f"{self.why}: {body['text']}"
                self.at, self.picked = body["threadId"], None
                self.end_run_to_cursor()
                self.refresh()
                if self.why == "Paused":
                    self.why = f"paused after {self.steps_done - self.steps_before} steps"
            elif name == "terminated":
                self.is_running, self.is_over = False, True

    def refresh(self, follows: bool = True) -> None:
        """Requests everything that is shown. The current machine is the current thread's, if it follows."""
        self.threads = self.client.request("threads")["threads"]
        found = self.client.request("worldThreads")
        self.info, self.steps_done = {t["id"]: t for t in found["threads"]}, found["steps"]
        if self.at in self.info:
            self.client.request("worldSelect", threadId=self.at)
        self.machines = self.client.request("worldMachines")["machines"]
        mine = next((t for t in self.threads if t["id"] == self.at), None)
        if mine and follows:
            self.machine = mine["machine"]
        self.frames = self.client.request("stackTrace", threadId=self.at)["stackFrames"]
        # The program's own call, if the innermost is one of the JDK's.
        self.call = next((i for i, f in enumerate(self.frames) if "source" in f), 0)
        self.refresh_call()
        self.load_page()

    def refresh_call(self) -> None:
        self.locals, self.memory = [], []
        self.points = {}
        for b in self.client.request("worldBreakpoints")["breakpoints"]:
            if "path" in b:
                self.points.setdefault(b["path"], set()).add(b["line"])
        if not self.frames:
            return
        f = self.frames[self.call]
        for scope in self.client.request("scopes", frameId=f["id"])["scopes"]:
            found = self.client.request("variables", variablesReference=scope["variablesReference"])["variables"]
            if scope["name"].startswith("Memory"):
                self.memory = [(v, self.client.request("variables", variablesReference=v["variablesReference"])["variables"])
                               for v in found]
            else:
                self.locals += found
        path = f.get("source", {}).get("path")
        if path and path != self.path:
            self.path, self.source = path, self.text_of_source(path).splitlines()
        if path:
            self.cursor = f["line"]

    def text_of_source(self, path: str) -> str:
        """A source file's text: read here, or asked for if the debugger is where the file is and the screen is not."""
        try:
            return pathlib.Path(path).read_text(encoding="utf-8", errors="replace")
        except OSError:
            return self.client.request("source", source={"path": path}, sourceReference=0)["content"]

    def load_page(self) -> None:
        """Requests what the current page shows, if the program stands still."""
        if self.is_running or self.is_over or self.page == "SOURCE":
            return
        try:
            self.rows[self.page] = self.page_rows()
        except Refusal as e:
            self.rows[self.page] = [(str(e), "split")]
        wanted = self.wanted.get(self.page)
        if wanted and self.page not in JUMPS:
            self.rows[self.page] = [r for r in self.rows[self.page] if wanted in r[0] or r[1].startswith("head")]
        if self.page == "CONSOLE" and self.page not in self.lines:
            self.lines[self.page] = len(self.rows[self.page]) - 1
        if self.page == "STEPS":
            self.on_a_row(self.row_steps)
        elif self.page == "SNAPSHOTS":
            self.on_a_row(self.row_kept)
        elif self.page == "FAULTS":
            self.on_a_row(self.row_faults)

    def page_rows(self) -> list[Row]:
        if self.page == "HELP":
            return [(line, "head" if line[:1].strip() else "") for line in HELP.split("\n")]
        if self.page == "STEPS":
            return self.steps_rows()
        if self.page == "SNAPSHOTS":
            return self.kept_rows()
        if self.page == "CHANGES":
            return self.changes_rows()
        if self.page == "FAULTS":
            return self.faults_rows()
        if self.page == "STATE":
            return self.tree_rows()
        if self.page == "HEAP" and self.heap_of:
            return self.objects_rows()
        parts = LOOKS[self.page] + ((ALL_MEMORY,) if self.page == "MEMORY" and self.shows_jdk else ())
        asked = {"machine": self.machine, "components": [c for _, c in parts]}
        texts = self.client.request("worldLook", **asked)["texts"]
        # The same before the last move: a line that was not there then is marked.
        before = self.client.request("worldLook", before=True, **asked)["texts"] if self.page in MARKED else None
        found = [(heading, component, text, was) for (heading, component), text, was in zip(parts, texts, before or [None] * len(parts))]
        if self.page == "MEMORY":
            found[2:2] = self.own_memory()
        rows: list[Row] = []
        for heading, component, text, was in found:
            if len(found) > 1 or self.page == "CONSOLE":
                rows.append((heading, "head"))
            known = None if was is None else set(was.splitlines())
            lines = [line for line in text.splitlines() if not line.startswith(ELSEWHERE.get(component, ()))]
            rows += [marked((f"  {line}" if len(found) > 1 else line, ""), known is not None and line not in known) for line in lines]
            if len(found) > 1 and self.page != "CONSOLE" and not [line for line in lines if not line.startswith("process ")]:
                rows.append(("  none", ""))
        if self.page == "HEAP":
            self.heap_lines = [words for words, _ in rows]
        if self.page == "CONSOLE":
            said = self.console if self.console[-1] else self.console[:-1]
            rows += [("LOG", "head"), *((f"  {line}", "") for line in said)]
        if self.page == "THREADS":
            rows = self.threads_rows() + rows
        return rows or [("nothing", "")]

    def own_memory(self) -> list[tuple[str, str, str, Optional[str]]]:
        """The parts of MEMORY that are the program's own, each with its heading, no component, its text, and its text
        before the last move if something has moved: the static fields of its classes, and the objects that those and
        the current thread's locals lead to."""
        asked = {"machine": self.machine, **({"threadId": self.at} if self.at in self.info else {})}
        now = self.client.request("worldMemory", **asked)["parts"]
        before = self.client.request("worldMemory", before=True, **asked)["parts"]
        return [(part["heading"], "", part["text"], was and was["text"]) for part, was in zip(now, before or [None] * len(now))]

    # The heap: classes, their objects, and the fields of those

    def class_under_cursor(self) -> Optional[tuple[int, int, str]]:
        """The class of the line of the heap's list that the cursor is on, with the machine and the process whose it is."""
        rows = self.rows.get("HEAP", [])
        at = self.lines.get("HEAP", 0)
        found = HEAP_CLASS.fullmatch(rows[at][0]) if at < len(rows) else None
        if not found or found[3] in ("class", "total") or rows[at][0] not in self.heap_lines:
            return None
        # The process is named in a line above its classes.
        above = self.heap_lines[:self.heap_lines.index(rows[at][0])]
        process = next((m for line in reversed(above) if (m := re.match(r"\s*process (\d+)/(\d+):", line))), None)
        return (int(process[1]), int(process[2]), found[3]) if process else None

    def objects_rows(self) -> list[Row]:
        """The objects of the chosen class, each with who made it if that is known; and below an open one its fields."""
        machine, process, name = self.heap_of
        where = {"machine": machine, "process": process}
        found = self.client.request("worldObjects", className=name, **where)
        count = f"the first {len(found['objects'])}" if found["more"] else str(len(found["objects"]))
        rows: list[Row] = [(f"OBJECTS  of {name}: {count}", "head")]
        for o in found["objects"]:
            is_open = o["address"] in self.heap_open
            rows.append((f"{'-' if is_open else '+'} {o['shown']}{'  made by ' + o['made'] if o['made'] else ''}", ""))
            if is_open:
                lines = self.client.request("worldObject", address=o["address"], **where)["lines"]
                rows += [(f"    {line.strip()}", "") for line in lines[1:]] or [("    it has no fields", "")]
        return rows

    def choose_on_heap(self) -> None:
        """Enter on a class lists its objects; on an object, it opens or closes its fields."""
        if self.heap_of is None:
            self.heap_of = self.class_under_cursor()
            if self.heap_of:
                # The text that the classes were to have is not one for their objects.
                self.heap_line, self.heap_open, self.heap_wanted = self.lines.get("HEAP", 0), set(), self.wanted.pop("HEAP", "")
                self.lines["HEAP"] = 1
        else:
            rows = self.rows.get("HEAP", [])
            at = self.lines.get("HEAP", 0)
            found = re.match(r"[+-] \S+?@(\d+)", rows[at][0]) if at < len(rows) else None
            if found:
                self.heap_open ^= {int(found[1])}
        self.load_page()

    def leave_objects(self) -> None:
        """Back from the objects of a class to the list of classes."""
        if self.heap_of:
            self.heap_of = None
            self.lines["HEAP"], self.wanted["HEAP"] = self.heap_line, self.heap_wanted
            self.load_page()

    # Threads, steps and kept moments

    def threads_rows(self) -> list[Row]:
        """A table of the current machine's threads, and below it the stack of the thread under the cursor."""
        # Anew: a command may have held a thread, or freed it.
        self.info = {t["id"]: t for t in self.client.request("worldThreads")["threads"]}
        mine = [t for t in self.info.values() if t["machine"] == self.machine]
        at = self.lines.get("THREADS", 0)
        under = self.row_threads[at] if at < len(self.row_threads) else None
        ids = [t["id"] for t in mine]
        if self.picked not in ids:
            # The page is new, or the program went on: the cursor is on the current thread.
            self.picked = self.at if self.at in ids else next(iter(ids), None)
            self.lines["THREADS"] = ids.index(self.picked) + 1 if self.picked in ids else 0
        elif under in ids:
            self.picked = under
        def cells(t: dict) -> tuple[str, ...]:
            owner = f"{t['owner']} {t['ownerName'] or ''}".strip() if t["owner"] else ""
            state = t["state"] + (" (held)" if t["held"] else "")
            return t["who"], t["name"], state, t["on"] or "", owner, str(t["stores"]), t["at"]

        table = [("", "ID", "NAME", "STATE", "WAITS ON", "HELD BY", "STORES", "AT")]
        table += [("▶" if t["id"] == self.at else "", *cells(t)) for t in mine]
        widths = [max(len(row[i]) for row in table) for i in range(len(table[0]))]
        # As they were before the last move: a thread whose line was another then, or that was not there, is marked.
        before = self.client.request("worldThreads", before=True)["threads"]
        was = None if before is None else {t["id"]: cells(t) for t in before}
        looks = ["head", *("now" if t["id"] == self.at else "" for t in mine)]
        differs = [False, *(was is not None and was.get(t["id"]) != cells(t) for t in mine)]
        rows: list[Row] = [marked(("  ".join(f"{words:<{w}}" for words, w in zip(row, widths)).rstrip(), look), is_changed)
                           for row, look, is_changed in zip(table, looks, differs)]
        if self.picked is None:
            rows.append(("  no live threads on this machine", ""))
        else:
            picked = self.info[self.picked]
            rows.append((f"STACK of {picked['who']} {picked['name']}  next: {picked['next']}", "head"))
            frames = self.client.request("stackTrace", threadId=self.picked)["stackFrames"]
            rows += [(f"  {f['name']}:{f['line']}", "") for f in frames] or [("  no stack frames", "")]
        self.row_threads = [None, *ids, *[None] * (len(rows) - len(ids) - 1)]
        return rows

    def choose_thread(self) -> None:
        """Enter on a line of the table: that thread becomes the current one."""
        at = self.lines.get("THREADS", 0)
        chosen = self.row_threads[at] if at < len(self.row_threads) else None
        if chosen is not None:
            self.at, self.did = chosen, ""
            self.why = "current thread selected"
            self.refresh(follows=False)

    def steps_rows(self) -> list[Row]:
        """The steps that can happen next under a heading for what they are steps of: threads first, then the machines' own."""
        self.steps = self.client.request("worldSteps")["steps"]
        rows: list[Row] = []
        self.row_steps = []
        width = max((len(s["step"]) for s in self.steps), default=0)
        names = max((len(s.get("name", "")) for s in self.steps), default=0)
        for part, heading in STEP_PARTS.items():
            some = [s for s in self.steps if ("thread" if "thread" in s else s["part"]) == part]
            if some:
                rows.append((heading, "head"))
                self.row_steps.append(None)
            for s in sorted(some, key=lambda s: s.get("thread", "")):
                name = f"{s.get('name', ''):<{names}}  " if part == "thread" and names else ""
                rows.append((f"{s['step']:<{width}}  {name}{self.about_step(s)}", ""))
                self.row_steps.append(s)
        return rows or [("no more steps possible: `:stop-reason` shows why", "")]

    def about_step(self, s: dict) -> str:
        """What a step does. Of a thread's next step: where the thread is, and the step as the status line names it."""
        me = next((t for t in self.info.values() if t["who"] == s["step"]), None)
        return f"at {me['at']}: {me['next']}" if me and me["at"] and me["next"] != "begins" else s["about"]

    def kept_rows(self) -> list[Row]:
        """The moments that were kept, each with its step count."""
        kept = self.client.request("worldPlaces")["places"]
        self.row_kept = [None, *(k["name"] for k in kept)]
        width = max((len(k["name"]) for k in kept), default=0)
        rows: list[Row] = [(f"SNAPSHOTS  now at step {self.steps_done}", "head")]
        rows += [(f"{k['name']:<{width}}  after {k['steps']} steps", "") for k in kept]
        return rows + ([] if kept else [("  none: K saves one, and `:snapshot NAME` saves one with a name", "")])

    def changes_rows(self) -> list[Row]:
        """What the last move changed: values in memory, new objects, threads and the console, each under its heading."""
        found = self.client.request("worldChanges", all=self.shows_jdk)
        self.row_changes = found["rows"]
        steps = f"{found['steps']} step{'' if found['steps'] == 1 else 's'}{' back' if found['back'] else ''}" if "steps" in found else ""
        self.changes_title = f"CHANGES  since the last command{f', {steps}' if steps else ''}"
        return [(r["text"], "head" if r["kind"] == "head" else "") for r in self.row_changes]

    def choose_change(self) -> None:
        """Enter on a value says who stored it last, and on a new object who made it."""
        at = self.lines.get("CHANGES", 0)
        row = self.row_changes[at] if at < len(self.row_changes) else {}
        if row.get("kind") in ("memory", "object"):
            where = {k: row[k] for k in ("machine", "process", "address")}
            found = self.client.request("worldOrigin", made=row["kind"] == "object", **where)
            self.say(f"{row['text'].split('  by ')[0].strip()}: {found['shown']}")

    def faults_rows(self) -> list[Row]:
        """The faults that can be done now, under a heading for the part of the world that each is one of."""
        faults = self.client.request("worldFaults")["faults"]
        rows: list[Row] = []
        self.row_faults = []
        width = max((len(f["step"]) for f in faults), default=0)
        for part, heading in FAULT_PARTS.items():
            some = [f for f in faults if f["part"] == part]
            if some:
                rows.append((heading, "head"))
                self.row_faults.append(None)
            rows += [(f"  {f['step']:<{width}}  {f['about']}".rstrip(), "") for f in some]
            self.row_faults += some
        return rows or [("no fault can be injected now", "")]

    def choose_fault(self) -> None:
        """Enter on a fault: it happens. The cursor stays on the same fault if it can happen again, or else where it was."""
        at = self.lines.get("FAULTS", 0)
        fault = self.row_faults[at] if at < len(self.row_faults) else None
        if fault is not None:
            self.do_command(f"faults {fault['step']}")
            self.did = f"{fault['step']} {fault['about']}".strip()
            self.on_a_row([f and f["step"] for f in self.row_faults], fault["step"])

    def choose_kept(self) -> None:
        at = self.lines.get("SNAPSHOTS", 0)
        name = self.row_kept[at] if at < len(self.row_kept) else None
        if name is not None:
            self.do_command(f"restore {name}")
            # Back there, the list has done its work: the page that was left shows the moment.
            self.to_page(self.before)

    def keep(self) -> None:
        """This moment is kept under the next number that no kept moment has."""
        names = {k["name"] for k in self.client.request("worldPlaces")["places"]}
        name = next(str(n) for n in range(1, len(names) + 2) if str(n) not in names)
        self.do_command(f"snapshot {name}")
        self.why = f"kept as {name}: k lists the snapshots"

    def on_a_row(self, rows: list, wanted: object = None, by: int = 1) -> None:
        """Puts the cursor of the page on a line that has something to choose: the one with what is wanted, or the nearest
        from where it is, first in the direction that it moved."""
        at = min(self.lines.get(self.page, 0), max(len(rows) - 1, 0))
        if wanted is not None and wanted in rows:
            at = rows.index(wanted)
        there = [i for i, r in enumerate(rows) if r is not None]
        ahead = [i for i in there if (i >= at if by > 0 else i <= at)]
        if there:
            self.lines[self.page] = (min(ahead) if by > 0 else max(ahead)) if ahead else min(there, key=lambda i: abs(i - at))

    # The tree

    def state(self, path: str) -> object:
        return self.client.request("worldState", path=path, depth=1)["value"]

    def tree_rows(self) -> list[Row]:
        """The world's state, a field in a line, and what is in each open one below it. `nodes` says of each line what
        Enter does there: `open` or `close` a path, or show `more` of it."""
        rows: list[Row] = []
        self.nodes = []

        def said_of(v: object) -> str:
            text = v.get(_state.FIRST) if _state.is_cut(v) else None
            return f"{json.dumps(text[:60], ensure_ascii=False)}... ({v[_state.MORE]})" if isinstance(text, str) else _state.brief(v)

        def add(path: str, depth: int) -> None:
            value = self.state(path)
            found, total = _state.parts(value), _state.count(value)
            # What each part said before the last move; None if the path was not there, or nothing has moved yet.
            try:
                before = self.client.request("worldState", path=path, depth=1, before=True)["value"]
            except Refusal:
                before = None
            was = None if before is None else {key: said_of(v) for key, v in _state.parts(before)}
            limit = min(self.limits.get(path, MOST), total or 0)
            while len(found) < limit:
                more = _state.parts(self.state(f"{path}/{len(found)}..{limit}"))
                if not more:
                    break
                found += more if isinstance(value.get(_state.FIRST), dict) else [(str(len(found) + i), v) for i, (_, v) in enumerate(more)]
            about = _state.descriptions(frozenset(value)) if isinstance(value, dict) and not _state.is_cut(value) else {}
            for key, v in found:
                child = f"{path}/{key}" if path else key
                text = v.get(_state.FIRST) if _state.is_cut(v) else None
                is_leaf = _state.is_plain(v) and not _state.is_cut(v) or isinstance(text, str)
                said = said_of(v)
                mark = " " if is_leaf else "-" if child in self.open else "+"
                usual = _state.usual_name(child)
                name = f"{key} ({usual})" if usual else key
                line = f"{'  ' * depth}{mark} {name}: {said}".rstrip()
                if key in about:
                    line = f"{line:<44}  # {about[key]}"
                rows.append(marked((line, ""), was is not None and was.get(key) != said))
                self.nodes.append(("leaf" if is_leaf else "close" if child in self.open else "open", child))
                if not is_leaf and child in self.open:
                    add(child, depth + 1)
            if total and total > len(found):
                rows.append((f"{'  ' * depth}  ... {total - len(found)} more: enter shows the next {MOST}", "frame"))
                self.nodes.append(("more", path))

        add("", 0)
        return rows

    def choose_node(self, wanted: Optional[str] = None) -> None:
        """Enter on a line of the tree; or only what opens it, or closes it."""
        at = self.lines.get("STATE", 0)
        if at >= len(self.nodes):
            return
        does, path = self.nodes[at]
        if does == "leaf" and wanted is None:
            return self.say("\n".join(_state.lines(self.client.request("worldState", path=path, depth=2)["value"])))
        if wanted == "close" and does != "close":
            # To the line of what it is in.
            above = [i for i, (_, p) in enumerate(self.nodes[:at]) if path.startswith(p + "/")]
            self.lines["STATE"] = above[-1] if above else at
            return
        if wanted not in (None, does):
            return
        if does == "open":
            self.open.add(path)
        elif does == "close":
            self.open.discard(path)
        elif does == "more":
            self.limits[path] = self.limits.get(path, MOST) + MOST
        self.load_page()

    # What is done

    def resume(self, command: str, **more: Any) -> None:
        alone = {"singleThread": True} if self.is_alone and command in ("continue", "next", "stepIn", "stepOut") else {}
        # One step does what the thread stood before.
        is_one = command == "next" and more.get("granularity") == "instruction"
        did = self.info.get(self.at, {}).get("next", "") if is_one else ""
        self.client.request(command, threadId=self.at, **alone, **more)
        self.is_running, self.why, self.did = True, "running", did
        self.steps_before = self.progress = self.steps_done

    def run_to_cursor(self, back: bool = False) -> None:
        """Goes on to the line of the cursor, or back to the last time there, by a breakpoint that is there until it stops."""
        if self.path is None:
            raise Refusal("no source available here")
        before = set(self.breaks.get(self.path, ()))
        wanted = sorted(before | {self.cursor})
        answer = self.client.request("setBreakpoints", source={"path": self.path}, breakpoints=[{"line": n} for n in wanted])
        self.temporary = self.path, before
        if not answer["breakpoints"][wanted.index(self.cursor)]["verified"]:
            self.end_run_to_cursor()
            raise Refusal("no code at or after cursor line")
        self.resume("reverseContinue" if back else "continue")

    def end_run_to_cursor(self) -> None:
        if self.temporary:
            path, lines = self.temporary
            self.temporary = None
            self.client.request("setBreakpoints", source={"path": path}, breakpoints=[{"line": n} for n in sorted(lines)])

    def key(self, key: str) -> None:
        """Handles a key press, given by its letter or name. While a command is being typed, all keys go to it."""
        if self.typed is not None:
            return self.type_key(key)
        steps: dict[str, Callable[[], None]] = {
            "n": lambda: self.resume("next"), "s": lambda: self.resume("stepIn"), "o": lambda: self.resume("stepOut"),
            "i": lambda: self.resume("next", granularity="instruction"), "c": lambda: self.resume("continue"),
            "N": lambda: self.resume("stepBack"), "I": lambda: self.resume("stepBack", granularity="instruction"),
            "C": lambda: self.resume("reverseContinue"),
        }
        others: dict[str, Callable[[], None]] = {
            "t": self.next_thread, "T": lambda: self.next_thread(-1), "backspace": self.undo, "U": self.undo,
            "k": lambda: self.to_page("SNAPSHOTS"), "K": self.keep, "D": lambda: self.to_page("CHANGES"),
            "F": lambda: self.to_page("FAULTS"), "u": lambda: self.to_call(self.call + 1), "d": lambda: self.to_call(self.call - 1),
            "a": self.toggle_alone, "?": lambda: self.to_page(self.before if self.page == "HELP" else "HELP"),
            "J": self.toggle_jdk,
            ":": self.start_typing, "/": lambda: self.start_typing(True), "up": lambda: self.move_cursor(-1), "down": lambda: self.move_cursor(1),
            "page up": lambda: self.move_cursor(-20), "page down": lambda: self.move_cursor(20),
            "home": lambda: self.move_cursor(-10 ** 9), "end": lambda: self.move_cursor(10 ** 9),
            "tab": lambda: self.next_page(1), "shift tab": lambda: self.next_page(-1),
            "M": lambda: self.to_machine((self.machine + 1) % max(len(self.machines), 1)),
            **{str((i + 1) % 10): (lambda name=name: self.to_page(name)) for i, name in enumerate(PAGES[:10])},
        }
        of_pages: dict[tuple[str, str], Callable[[], None]] = {
            ("SOURCE", "b"): self.toggle_breakpoint, ("SOURCE", "m"): self.toggle_memory,
            ("SOURCE", "r"): self.run_to_cursor, ("SOURCE", "R"): lambda: self.run_to_cursor(True),
            ("THREADS", "enter"): self.choose_thread, ("SNAPSHOTS", "enter"): self.choose_kept,
            ("STEPS", "enter"): self.choose_step, ("STATE", "enter"): self.choose_node,
            ("HEAP", "enter"): self.choose_on_heap, ("HEAP", "escape"): self.leave_objects, ("HEAP", "left"): self.leave_objects,
            ("STATE", "right"): lambda: self.choose_node("open"), ("STATE", "left"): lambda: self.choose_node("close"),
            ("HELP", "escape"): lambda: self.to_page(self.before), ("SNAPSHOTS", "escape"): lambda: self.to_page(self.before),
            ("SNAPSHOTS", "k"): lambda: self.to_page(self.before),
            ("CHANGES", "enter"): self.choose_change, ("CHANGES", "escape"): lambda: self.to_page(self.before),
            ("CHANGES", "D"): lambda: self.to_page(self.before),
            ("FAULTS", "enter"): self.choose_fault, ("FAULTS", "escape"): lambda: self.to_page(self.before),
            ("FAULTS", "F"): lambda: self.to_page(self.before),
        }
        try:
            if self.is_running:
                if key in ("p", "escape"):
                    self.client.request("pause", threadId=self.at or 1)
            elif (self.page, key) in of_pages:
                of_pages[self.page, key]()
            elif key in steps:
                steps[key]()
            elif key in others:
                others[key]()
        except Refusal as e:
            self.why = str(e)

    def type_key(self, key: str) -> None:
        if key == "enter":
            words, self.typed = self.typed.strip(), None
            if self.finds and self.page in JUMPS:
                self.find_next(words)
            elif self.finds:
                self.wanted[self.page] = words
                self.lines.pop(self.page, None)
                self.load_page()
            elif words:
                self.do_command(words)
        elif key == "escape":
            self.typed = None
        elif key == "backspace":
            self.typed = self.typed[:-1]
        elif len(key) == 1:
            self.typed += key

    def find_next(self, words: str) -> None:
        """On a page whose lines the cursor chooses from, the cursor goes to the next line that has a text, from the
        top again after the last one."""
        lines = self.source if self.page == "SOURCE" else [text for text, _ in self.rows.get(self.page, [])]
        at = self.cursor - 1 if self.page == "SOURCE" else self.lines.get(self.page, 0)
        found = next((i for i in [*range(at + 1, len(lines)), *range(at + 1)] if words and words in lines[i]), None)
        if found is None:
            self.why = f"no line here has {words}" if words else self.why
        else:
            self.move_cursor(found - at)

    def start_typing(self, finds: bool = False) -> None:
        self.typed, self.finds = "", finds

    def do_command(self, words: str) -> None:
        self.say(f"> {words}")
        if m := re.fullmatch(r"machine (\d+)", words):
            return self.to_machine(int(m[1]))
        try:
            # Without a call it is about the current thread.
            frame = {"frameId": self.frames[self.call]["id"]} if self.frames else {}
            answer = self.client.request("evaluate", expression=words, context="repl", **frame)
        except Refusal as e:
            return self.say(str(e))
        self.say(answer["result"])
        # A command that changed something is followed by where the program stands now.
        self.is_running = True
        self.wait(10 if answer.get("changed") else 0.01)
        self.is_running = False
        if not answer.get("changed"):
            # It may have given a tag, or a value: what is shown is asked for again, and the cursor stays.
            cursor = self.cursor
            self.refresh_call()
            self.cursor = cursor
            self.load_page()

    def say(self, words: str) -> None:
        if self.console[-1]:
            self.console.append("")
        self.console[-1:] = [*words.split("\n"), ""]

    def next_thread(self, by: int = 1) -> None:
        ids = [t["id"] for t in self.threads]
        self.at = ids[(ids.index(self.at) + by) % len(ids)] if self.at in ids else ids[0]
        self.why, self.did, self.picked = "current thread selected", "", None
        self.refresh()

    def undo(self) -> None:
        """Back to before the last key or command that moved the program."""
        self.did = ""
        self.do_command("undo")

    def to_call(self, n: int) -> None:
        if 0 <= n < len(self.frames):
            self.call = n
            self.refresh_call()

    def to_page(self, name: str) -> None:
        if self.page in PAGES:
            self.before = self.page
        self.page, self.picked = name, None
        self.load_page()

    def next_page(self, by: int) -> None:
        at = PAGES.index(self.page if self.page in PAGES else self.before)
        self.to_page(PAGES[(at + by) % len(PAGES)])

    def to_machine(self, n: int) -> None:
        """Another machine becomes the current one, and one of its threads, if it has any, the current thread."""
        if not 0 <= n < max(len(self.machines), 1):
            return self.say(f"there is no machine {n}")
        self.machine = n
        self.at = next((t["id"] for t in self.threads if t["machine"] == n), self.at)
        self.refresh(follows=False)

    def choose_step(self) -> None:
        """Enter on a step: it happens. The cursor stays on the same step if it can happen again, or else where it was."""
        at = self.lines.get("STEPS", 0)
        step = self.row_steps[at] if at < len(self.row_steps) else None
        if step is not None:
            self.do_command(f"execute {step['step']}")
            self.did = f"{step['step']} {step['about']}".strip()
            names = [s and s["step"] for s in self.row_steps]
            self.on_a_row(names, step["step"])

    def move_cursor(self, by: int) -> None:
        if self.page == "SOURCE":
            self.cursor = min(max(self.cursor + by, 1), max(len(self.source), 1))
        else:
            last = max(len(self.rows.get(self.page, ())) - 1, 0)
            self.lines[self.page] = min(max(self.lines.get(self.page, 0) + by, 0), last)
            if self.page == "STEPS":
                self.on_a_row(self.row_steps, by=by)
            elif self.page == "FAULTS":
                self.on_a_row(self.row_faults, by=by)
            elif self.page == "THREADS" and not self.is_running and not self.is_over:
                # The stack below the table is that of the thread under the cursor.
                self.load_page()

    def toggle_alone(self) -> None:
        self.is_alone = not self.is_alone
        self.why = "running current thread only" if self.is_alone else "running all threads"

    def toggle_memory(self) -> None:
        self.all_memory = not self.all_memory

    def toggle_jdk(self) -> None:
        """MEMORY and CHANGES show the JDK's own classes too, or no longer."""
        self.shows_jdk = not self.shows_jdk
        self.why = "showing JDK classes" if self.shows_jdk else "hiding JDK classes"
        self.load_page()

    def toggle_breakpoint(self) -> None:
        if self.path is None:
            raise Refusal("no source available here")
        lines = self.breaks.setdefault(self.path, set())
        lines ^= {self.cursor}
        answer = self.client.request("setBreakpoints", source={"path": self.path}, breakpoints=[{"line": n} for n in sorted(lines)])
        # Where there is no code it is at the next line that has some.
        self.breaks[self.path] = {b["line"] for b in answer["breakpoints"] if b["verified"]}

    # What is seen

    def draw(self, width: int, height: int) -> list[Line]:
        """Draws the whole screen with the given number of lines and characters per line."""
        said = self.console if self.console[-1] else self.console[:-1]
        # The console below has a quarter of the screen once it has that much to show; the page of keys has all of it.
        below = 0 if self.page == "HELP" else min(max(height // 4, 4), max(len(said), 2))
        above = height - below - (5 if below else 4)
        right = max(width // 3, 24)
        left = width - right - 1
        lines: list[Line] = [self.tabs(width)]
        if self.page == "SOURCE":
            name = pathlib.Path(self.path).name if self.path else "no source"
            lines.append([(cut(f" {name}", left), "title"), ("│", "frame"), (cut(f" {self.counted()}", right), "title")])
            sides = self.sides()[:above]
            for i, source in enumerate(self.sources(above)):
                side = sides[i] if i < len(sides) else ("", "")
                lines.append([(cut(source[0], left), source[1]), ("│", "frame"), (cut(side[0], right), side[1])])
            lines.append([("─" * left + "┴" + "─" * right, "frame")])
        else:
            rows = self.rows.get(self.page, [])
            at = min(self.lines.get(self.page, 0), max(len(rows) - 1, 0))
            top = min(self.tops.get(self.page, 0), at, max(len(rows) - above, 0))
            top = self.tops[self.page] = max(top, at - above + 1)
            lines.append([(cut(f" {self.title()}  line {at + 1} of {len(rows)}", left), "title"), ("│", "frame"),
                          (cut(f" {self.counted()}", right), "title")])
            for i in range(top, top + above):
                words, look = rows[i] if i < len(rows) else ("", "")
                is_changed, look = look.endswith(CHANGED), look.removesuffix(CHANGED).strip()
                first = ">" if i == at and rows else "*" if is_changed else " "
                lines.append([(cut(f"{first}{words}", width), look or ("cursor" if i == at else CHANGED if is_changed else ""))])
            lines += [[("─" * width, "frame")]] if below else []
        shown = said[-below:] if below else []
        lines += [[(cut(f" {words}", width), "console")] for words in shown]
        lines += [[(" " * width, "")] for _ in range(below - len(shown))]
        lines.append([(cut(f" {self.status()}", width), "status")])
        lines.append([(cut(self.keys_line(width), width), "keys")])
        return lines

    def keys_line(self, width: int) -> str:
        """The last line: what is being typed; or the keys of the page, as many of them as fit, and where the others are."""
        if self.typed is not None:
            return f"{'/' if self.finds else ':'}{self.typed}_"
        if self.is_running:
            return " p pause"
        keys = PAGE_KEYS.get(self.page, GO_KEYS).split("  ")
        last = "?, esc close  q quit" if self.page == "HELP" else LAST_KEYS
        while keys and len("  ".join([*keys, last])) + 1 > width:
            keys.pop()
        return " " + "  ".join([*keys, last] if self.page != "HELP" else [last])

    def counted(self) -> str:
        """How many steps were done so far."""
        return f"after {self.steps_done} steps"

    def status(self) -> str:
        """In a line: why the program stands, the current thread and where it is, what the last step did, and its next
        step if other threads can see it: a load, a store, a lock."""
        if self.is_running:
            return f"running: {self.progress - self.steps_before} steps so far" if self.progress > self.steps_before else "running"
        me = self.info.get(self.at)
        # A thread that has not begun is nowhere yet, and says so.
        is_begun = bool(me) and me["next"] != "begins"
        where = f"{me['name'] or me['who']} {'at ' + (me['at'] or 'its beginning') if is_begun else me['at']}" if me else ""
        # A step of the thread's own code, which no other thread sees, is named on the page STEPS: here it says little.
        is_seen = bool(me) and me["next"] != "own" and not me["next"].startswith("own ")
        parts = [self.why, where, f"did: {self.did}" if self.did else "", f"next: {me['next']}" if is_seen else ""]
        return "  |  ".join(p for p in parts if p)

    def title(self) -> str:
        """Which page, and of which machine."""
        if self.page == "HELP":
            return "KEYS"
        if self.page == "SNAPSHOTS":
            return "SNAPSHOTS"
        if self.page == "CHANGES":
            return self.changes_title
        if self.page == "FAULTS":
            return "FAULTS  available now"
        name = next((m["name"] for m in self.machines if m["number"] == self.machine), "")
        wanted = f"  /{self.wanted[self.page]}" if self.wanted.get(self.page) else ""
        return f"{self.page}  machine {self.machine} {name}{f' of {len(self.machines)}' if len(self.machines) > 1 else ''}{wanted}"

    def tabs(self, width: int) -> Line:
        """The names of the pages, the current one marked. Where they don't all fit, they stand closer; and then those
        that have no key are left out, but for the current one."""
        def named(apart: str, names: Iterable[str]) -> list[tuple[str, str]]:
            return [(f"{apart}{(PAGES.index(n) + 1) % 10} {n}{apart}" if PAGES.index(n) < 10 else f"{apart}{n}{apart}", n) for n in names]

        found = named(" ", PAGES)
        if sum(len(words) for words, _ in found) > width:
            found = named("", PAGES)
        if sum(len(words) + 1 for words, _ in found) > width:
            found = named("", [n for i, n in enumerate(PAGES) if i < 10 or n == self.page])
            found.append(("tab: more" if sum(len(words) + 1 for words, _ in found) + 10 <= width else "tab", ""))
        apart = "" if found[0][0].startswith(" ") else " "
        line: Line = []
        left = width
        for words, name in found:
            words = f"{apart}{words}"[:left]
            line.append((words, "tab" if name == self.page else "title"))
            left -= len(words)
        return [*line, (" " * left, "title")]

    def sources(self, height: int) -> Iterable[tuple[str, str]]:
        first = min(max(self.cursor - height // 2, 1), max(len(self.source) - height + 1, 1))
        now = self.frames[self.call]["line"] if self.frames and self.frames[self.call].get("source", {}).get("path") == self.path else 0
        breaks = self.breaks.get(self.path or "", set()) | self.points.get(self.path or "", set())
        for n in range(first, first + height):
            if n > len(self.source):
                yield "", ""
                continue
            marks = f"{'●' if n in breaks else ' '}{'▶' if n == now else ' '}"
            yield f"{marks}{n:4} {self.source[n - 1].expandtabs(4)}", "now" if n == now else "cursor" if n == self.cursor else ""

    def sides(self) -> list[tuple[str, str]]:
        def named(variables: Iterable[dict]) -> list[tuple[str, str]]:
            return [beside(f"  {v['name']} = {v['value']}", "", v) for v in variables]

        def beside(words: str, look: str, v: dict) -> tuple[str, str]:
            """A line for a variable: one that is not as it was before the last move has a `*` before it."""
            return (f"*{words[1:]}", look or CHANGED) if v.get("changed") else (words, look)

        rows = [("THREADS", "head")]
        rows += [(f"{'▶' if t['id'] == self.at else ' '} {t['name']}", "now" if t["id"] == self.at else "") for t in self.threads]
        rows.append(("STACK", "head"))
        for i, f in enumerate(self.frames):
            if "source" in f or i == self.call:
                rows.append((f"{'▶' if i == self.call else ' '} {f['name']}:{f['line']}", "now" if i == self.call else ""))
        rows += [("VARIABLES", "head"), *named(self.locals)]
        rows.append(("MEMORY", "head"))
        for v, threads in self.memory:
            is_split = any(t["value"] != v["value"] for t in threads)
            if is_split or self.all_memory:
                rows += [beside(f"  {v['name']} = {v['value']}", "split" if is_split else "", v)]
                rows += [(f"    {t['name']}: {t['value']}", "split" if t["value"] != v["value"] else "") for t in threads]
        if self.memory and rows[-1][1] == "head":
            rows.append(("  same value in all threads", ""))
        return rows


def marked(row: Row, is_changed: bool) -> Row:
    """The row, which is drawn with a `*` before it if it is not as it was before the last move."""
    return (row[0], f"{row[1]} {CHANGED}".strip()) if is_changed else row


def cut(words: str, width: int) -> str:
    """Makes the text the given width, whatever its original length."""
    words = "".join(c if c.isprintable() else " " for c in words)
    return words[:width - 1] + "…" if len(words) > width else words.ljust(width)


#: Other names that `printed` takes for keys.
NAMES = {"pgup": "page up", "pgdn": "page down", "page-up": "page up", "page-down": "page down", "esc": "escape",
         "shift-tab": "shift tab", "space": " ", "return": "enter"}


def keys_of(words: str) -> list[str]:
    """The keys that a text names: letters and names of keys with spaces between them, as in `n n 3 down enter`. A
    word that begins with a colon is a command up to the next `enter`, or to the end: `:look disk enter 8`. So is a
    word that begins with a slash, the text that a page's lines are to have: `/Till enter`."""
    keys: list[str] = []
    command: Optional[list[str]] = None
    for word in words.split():
        if command is not None and word != "enter":
            command.append(word)
        elif command is not None:
            keys += [*" ".join(command), "enter"]
            command = None
        elif word.startswith((":", "/")) and len(word) > 1:
            command = [word]
        else:
            keys.append(NAMES.get(word, word))
    return keys + ([*" ".join(command), "enter"] if command is not None else [])


def text_of(drawn: list[Line]) -> str:
    """A drawn screen as plain text."""
    return "\n".join("".join(words for words, _ in line).rstrip() for line in drawn)


def printed(keys: str, width: int = 120, height: int = 40, frames: bool = False,
            address: Optional[tuple[str, int]] = None, world: Optional[World] = None, **launch: Any) -> str:
    """The screen as plain text after these keys (see `keys_of`), without a terminal. With `frames`, the screen at the
    beginning and after each key, a line with the key before each. A program that still goes on after 20 seconds is paused.
    With an address, the screen of the debugger that listens there, which has the program. With a world, the screen of
    that world as a script built it."""
    screen = Screen(Client(address, world), address is not None, **launch)
    try:
        shown = [f"--- start\n{text_of(screen.draw(width, height))}"] if frames else []
        for key in keys_of(keys):
            screen.key(key)
            screen.wait(20)
            if screen.is_running:
                screen.key("p")
                screen.wait(60)
            if frames and screen.typed is None:
                shown.append(f"--- {key}\n{text_of(screen.draw(width, height))}")
        return "\n".join(shown) if frames else text_of(screen.draw(width, height))
    finally:
        screen.client.close()


def run(address: Optional[tuple[str, int]] = None, world: Optional[World] = None, **launch: Any) -> int:
    """Runs in the terminal until `q` is pressed. With an address, with the debugger that listens there. With a world, on
    that world as a script built it."""
    try:
        import curses
    except ImportError:
        raise ValueError("Python's curses module is required for the TUI; on Windows, install it with `pip install windows-curses`") from None
    screen = Screen(Client(address, world), address is not None, **launch)
    names = {curses.KEY_UP: "up", curses.KEY_DOWN: "down", curses.KEY_PPAGE: "page up", curses.KEY_NPAGE: "page down",
             curses.KEY_BACKSPACE: "backspace", curses.KEY_ENTER: "enter", curses.KEY_LEFT: "left", curses.KEY_RIGHT: "right",
             curses.KEY_HOME: "home", curses.KEY_END: "end", curses.KEY_BTAB: "shift tab"}
    letters = {"\n": "enter", "\r": "enter", "\x1b": "escape", "\x7f": "backspace", "\b": "backspace", "\t": "tab"}

    def show(window: Any) -> None:
        curses.curs_set(0)
        curses.use_default_colors()
        for i, colour in enumerate((curses.COLOR_CYAN, curses.COLOR_YELLOW, curses.COLOR_RED, curses.COLOR_GREEN), 1):
            curses.init_pair(i, colour, -1)
        looks = {"title": curses.A_REVERSE, "head": curses.color_pair(1) | curses.A_BOLD, "now": curses.color_pair(2) | curses.A_BOLD,
                 "cursor": curses.A_UNDERLINE, "split": curses.color_pair(3), "keys": curses.A_REVERSE, "console": curses.color_pair(4),
                 "frame": curses.A_DIM, "tab": curses.color_pair(2) | curses.A_BOLD, "status": curses.A_BOLD, CHANGED: curses.A_BOLD}
        window.timeout(50)
        while not screen.is_over:
            height, width = window.getmaxyx()
            window.erase()
            for y, line in enumerate(screen.draw(width, height) if height > 8 and width > 40 else []):
                x = 0
                for words, look in line:
                    # The last letter of the last line would have the terminal scroll.
                    room = width - x - (y == height - 1)
                    if words and room > 0:
                        window.addnstr(y, x, words, room, looks.get(look, 0))
                    x += len(words)
            window.refresh()
            try:
                key = window.get_wch()
            except curses.error:
                key = None
            except KeyboardInterrupt:
                # Ctrl-C pauses a program that runs, and is nothing else here: `q` is the end.
                key = "p"
            screen.wait(0.01)
            if key is not None:
                name = names.get(key) if isinstance(key, int) else letters.get(key, key)
                if name == "q" and screen.typed is None:
                    return
                if name:
                    screen.key(name)

    try:
        curses.wrapper(show)
    finally:
        screen.client.close()
    return 0

"""The debugger in one terminal screen, in pages: the source with threads, stack, variables and memory; and a page each for
all threads, the steps that can happen next, memory, the heap, the compiler, the system, the disk, the network, the
clock, the classes, the console, and the world's whole state as a tree.

Run with `python3 -m determino -cp classes Main`. `Screen` defines what is shown and what keys do without a terminal;
it sends requests as any editor does (`determino.client`). `printed` gives the screen after some keys as plain text."""
from __future__ import annotations

import json
import pathlib
import re
from typing import Any, Callable, Iterable, Optional

from . import _state
from .client import Client, Refusal

#: The pages in their order. The first ten have the keys 1 to 9 and 0.
PAGES = ("SOURCE", "THREADS", "STEPS", "MEMORY", "HEAP", "COMPILER", "OS", "DISK", "NETWORK", "STATE", "CLASSES", "CLOCK",
         "CONSOLE")
#: What a page shows of the current machine: headings, and under each a component as `look` gives it.
LOOKS = {
    "THREADS": (("MACHINES", "machines"), ("THREADS", "threads"), ("LOCKS", "locks")),
    "MEMORY": (("PROCESSORS", "processors"), ("STORES", "stores"), ("MEMORY", "memory")),
    "HEAP": (("HEAP", "heap"), ("COLLECTABLE", "gone")),
    "COMPILER": (("COMPILER", "compiler"),),
    "OS": (("OS", "os"),),
    "DISK": (("DISK", "disk"),),
    "NETWORK": (("NETWORK", "net"),),
    "CLASSES": (("CLASSES", "jvm"),),
    "CLOCK": (("CLOCK", "clock"),),
    "CONSOLE": (("CONSOLE", "console"),),
}
KEYS = "n line  s into  o out  c go  N,C back  b break  t thread  u,d call  1-0,tab page  : command  ? keys  q quit"
PAGE_KEYS = "arrows move  enter choose  / find  1-0,tab page  M machine  n,s,c go  N,C back  : command  ? keys  q quit"
HELP = """\
PAGES          1 SOURCE   the source, and beside it THREADS, STACK, VARIABLES and MEMORY
               2 THREADS  all machines, each thread of the current machine and what it waits for, and locks
               3 STEPS    each thing that can happen next: threads, stores on their way, the disk, packets, time
               4 MEMORY   the processor and its memory model, stores that not every thread has yet, each value in memory
               5 HEAP     objects and bytes by class, and what a collection can let go of
               6 COMPILER which methods are compiled, by which compiler, and the compiled code
               7 OS       processes, file descriptors, signals, open files
               8 DISK     files, what isn't safe yet, file locks        9 NETWORK  sockets, pipes, packets on their way
               0 STATE    the world's own state as a tree, every field by its name
               tab, shift-tab: the next page and the one before, also CLASSES, CLOCK and CONSOLE
               M  the next machine: all pages but SOURCE show the current one
MOVING         arrows, page up and down, home, end
               /  only the lines of the page with the text that follows; `/` and enter: all lines again
               enter  STEPS: this step happens.  STATE: open or close; right and left do the same
RUNNING        n  to the next line       s  into calls      o  out of the call     i  one step, an access to memory
               c  go, until a breakpoint                    p  pause               a  the current thread alone: on or off
GOING BACK     N  to the line before     I  one step        C  to the last breakpoint before, or the beginning
SOURCE         t  the next thread        u, d  the call's caller, or back
               m  MEMORY: all fields, or only those that threads have differently
               b  a breakpoint at the line marked by the cursor; again: none
               :break Class.field  before each write of a field
COMMANDS       :  one of the debugger's own, as `:print x`, `:views Main.x`, `:hold 1`, `:do drain 0/0/1`, `:look disk`,
                  `:state machines/0/clocks`, `:save FILE`, `:machine 1`, `:help`; or an expression
               ?  this page, and back            q  the end"""

#: A line of the screen, in pieces, each with how it is to look.
Line = list[tuple[str, str]]
#: A line of a page, and how it is to look.
Row = tuple[str, str]
#: So many elements of a long list in the tree, and as many more each time more are asked for.
MOST = 100


class Screen:
    """Manages what is shown and what keys do."""

    def __init__(self, client: Client, **launch: Any):
        self.client = client
        self.breaks: dict[str, set[int]] = {}
        self.fields: list[str] = []
        self.console: list[str] = [""]
        self.is_running, self.is_over, self.is_alone, self.all_memory = True, False, False, False
        self.why = "starting"
        #: What is being typed, a command or the text that a page's lines are to have, and which of the two.
        self.typed: Optional[str] = None
        self.finds = False
        #: Of a page: only the lines with this text are shown.
        self.wanted: dict[str, str] = {}
        self.threads: list[dict] = []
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
        client.request("launch", stopOnEntry=True, stopAtEnd=True, **launch)
        client.request("setExceptionBreakpoints", filters=["uncaught"])
        client.request("configurationDone")
        self.wait()

    # What comes

    def wait(self, seconds: Optional[float] = None) -> None:
        """Reads events until the program stops, or for at most the given time."""
        while self.is_running and (found := self.client.event(seconds)):
            name, body = found
            if name == "output":
                first, *more = body["output"].split("\n")
                self.console[-1] += first
                self.console += more
            elif name == "stopped":
                self.is_running = False
                self.why = body.get("description") or body["reason"]
                if body.get("text"):
                    self.why += f": {body['text']}"
                self.at = body["threadId"]
                self.refresh()
            elif name == "terminated":
                self.is_running, self.is_over = False, True

    def refresh(self, follows: bool = True) -> None:
        """Requests everything that is shown. The current machine is the current thread's, if it follows."""
        self.threads = self.client.request("threads")["threads"]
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
            self.path, self.source = path, pathlib.Path(path).read_text(encoding="utf-8", errors="replace").splitlines()
        if path:
            self.cursor = f["line"]

    def load_page(self) -> None:
        """Requests what the current page shows, if the program stands still."""
        if self.is_running or self.is_over or self.page == "SOURCE":
            return
        try:
            self.rows[self.page] = self.page_rows()
        except Refusal as e:
            self.rows[self.page] = [(str(e), "split")]
        wanted = self.wanted.get(self.page)
        if wanted and self.page not in ("STATE", "STEPS"):
            self.rows[self.page] = [r for r in self.rows[self.page] if wanted in r[0] or r[1] == "head"]
        if self.page == "CONSOLE" and self.page not in self.lines:
            self.lines[self.page] = len(self.rows[self.page]) - 1

    def page_rows(self) -> list[Row]:
        if self.page == "HELP":
            return [(line, "head" if line[:1].strip() else "") for line in HELP.split("\n")]
        if self.page == "STEPS":
            self.steps = self.client.request("worldSteps")["steps"]
            return [(f"{s['step']:<20} {s['about']}", "") for s in self.steps] or [("nothing can happen", "")]
        if self.page == "STATE":
            return self.tree_rows()
        parts = LOOKS[self.page]
        texts = self.client.request("worldLook", machine=self.machine, components=[c for _, c in parts])["texts"]
        rows: list[Row] = []
        for (heading, _), text in zip(parts, texts):
            if len(parts) > 1 or self.page == "CONSOLE":
                rows.append((heading, "head"))
            rows += [(f"  {line}" if len(parts) > 1 else line, "") for line in text.splitlines()]
        if self.page == "CONSOLE":
            said = self.console if self.console[-1] else self.console[:-1]
            rows += [("LOG", "head"), *((f"  {line}", "") for line in said)]
        return rows or [("nothing", "")]

    # The tree

    def state(self, path: str) -> object:
        return self.client.request("worldState", path=path, depth=1)["value"]

    def tree_rows(self) -> list[Row]:
        """The world's state, a field in a line, and what is in each open one below it. `nodes` says of each line what
        Enter does there: `open` or `close` a path, or show `more` of it."""
        rows: list[Row] = []
        self.nodes = []

        def add(path: str, depth: int) -> None:
            value = self.state(path)
            found, total = _state.parts(value), _state.count(value)
            limit = min(self.limits.get(path, MOST), total or 0)
            while len(found) < limit:
                more = _state.parts(self.state(f"{path}/{len(found)}..{limit}"))
                if not more:
                    break
                found += more if isinstance(value.get(_state.FIRST), dict) else [(str(len(found) + i), v) for i, (_, v) in enumerate(more)]
            for key, v in found:
                child = f"{path}/{key}" if path else key
                text = v.get(_state.FIRST) if _state.is_cut(v) else None
                is_leaf = _state.is_plain(v) and not _state.is_cut(v) or isinstance(text, str)
                said = f"{json.dumps(text[:60], ensure_ascii=False)}... ({v[_state.MORE]})" if isinstance(text, str) else _state.brief(v)
                mark = " " if is_leaf else "-" if child in self.open else "+"
                rows.append((f"{'  ' * depth}{mark} {key}: {said}".rstrip(), ""))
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
        self.client.request(command, threadId=self.at, **alone, **more)
        self.is_running, self.why = True, "running"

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
            "t": self.next_thread, "u": lambda: self.to_call(self.call + 1), "d": lambda: self.to_call(self.call - 1),
            "a": self.toggle_alone, "?": lambda: self.to_page(self.before if self.page == "HELP" else "HELP"),
            ":": self.start_typing, "/": lambda: self.start_typing(True), "up": lambda: self.move_cursor(-1), "down": lambda: self.move_cursor(1),
            "page up": lambda: self.move_cursor(-20), "page down": lambda: self.move_cursor(20),
            "home": lambda: self.move_cursor(-10 ** 9), "end": lambda: self.move_cursor(10 ** 9),
            "tab": lambda: self.next_page(1), "shift tab": lambda: self.next_page(-1),
            "M": lambda: self.to_machine((self.machine + 1) % max(len(self.machines), 1)),
            **{str((i + 1) % 10): (lambda name=name: self.to_page(name)) for i, name in enumerate(PAGES[:10])},
        }
        of_pages: dict[tuple[str, str], Callable[[], None]] = {
            ("SOURCE", "b"): self.toggle_breakpoint, ("SOURCE", "m"): self.toggle_memory,
            ("STEPS", "enter"): self.choose_step, ("STATE", "enter"): self.choose_node,
            ("STATE", "right"): lambda: self.choose_node("open"), ("STATE", "left"): lambda: self.choose_node("close"),
            ("HELP", "escape"): lambda: self.to_page(self.before),
        }
        try:
            if self.is_running:
                if key == "p":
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
            if self.finds:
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

    def start_typing(self, finds: bool = False) -> None:
        self.typed, self.finds = "", finds

    def do_command(self, words: str) -> None:
        self.say(f"> {words}")
        if m := re.fullmatch(r"break ([\w.$]+\.\w+)", words):
            self.fields = [f for f in self.fields if f != m[1]] if m[1] in self.fields else [*self.fields, m[1]]
            self.client.request("setDataBreakpoints", breakpoints=[{"dataId": f, "accessType": "write"} for f in self.fields])
            return self.say(f"before each write of: {', '.join(self.fields) or 'nothing'}")
        if m := re.fullmatch(r"machine (\d+)", words):
            return self.to_machine(int(m[1]))
        try:
            if self.frames:
                answer = self.client.request("evaluate", expression=words, context="repl", frameId=self.frames[self.call]["id"])
            else:
                # A thread that is in no call yet has no frame to name it by.
                who = next((t["who"] for t in self.threads if t["id"] == self.at), None)
                answer = self.client.request("worldCommand", words=words, thread=who)
        except Refusal as e:
            return self.say(str(e))
        self.say(answer["result"])
        # A command that changed something is followed by where the program stands now.
        self.is_running = True
        self.wait(10 if answer.get("changed") else 0.01)
        self.is_running = False
        if not answer.get("changed"):
            self.load_page()

    def say(self, words: str) -> None:
        if self.console[-1]:
            self.console.append("")
        self.console[-1:] = [*words.split("\n"), ""]

    def next_thread(self) -> None:
        ids = [t["id"] for t in self.threads]
        self.at = ids[(ids.index(self.at) + 1) % len(ids)] if self.at in ids else ids[0]
        self.refresh()

    def to_call(self, n: int) -> None:
        if 0 <= n < len(self.frames):
            self.call = n
            self.refresh_call()

    def to_page(self, name: str) -> None:
        if self.page != "HELP":
            self.before = self.page
        self.page = name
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
        at = self.lines.get("STEPS", 0)
        if at < len(self.steps):
            self.do_command(f"do {self.steps[at]['step']}")

    def move_cursor(self, by: int) -> None:
        if self.page == "SOURCE":
            self.cursor = min(max(self.cursor + by, 1), max(len(self.source), 1))
        else:
            last = max(len(self.rows.get(self.page, ())) - 1, 0)
            self.lines[self.page] = min(max(self.lines.get(self.page, 0) + by, 0), last)

    def toggle_alone(self) -> None:
        self.is_alone = not self.is_alone
        self.why = "running current thread only" if self.is_alone else "running all threads"

    def toggle_memory(self) -> None:
        self.all_memory = not self.all_memory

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
        below = max(height // 4, 4)
        above = height - below - 4
        right = max(width // 3, 24)
        left = width - right - 1
        lines: list[Line] = [self.tabs(width)]
        if self.page == "SOURCE":
            name = pathlib.Path(self.path).name if self.path else "no source"
            lines.append([(cut(f" {name}", left), "title"), ("│", "frame"), (cut(f" {self.why}", right), "title")])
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
                          (cut(f" {self.why}", right), "title")])
            for i in range(top, top + above):
                words, look = rows[i] if i < len(rows) else ("", "")
                lines.append([(cut(f"{'>' if i == at and rows else ' '}{words}", width), look or ("cursor" if i == at else ""))])
            lines.append([("─" * width, "frame")])
        said = self.console if self.console[-1] else self.console[:-1]
        shown = said[-below:]
        lines += [[(cut(f" {words}", width), "console")] for words in shown]
        lines += [[(" " * width, "")] for _ in range(below - len(shown))]
        keys = f"{'/' if self.finds else ':'}{self.typed}_" if self.typed is not None else " p pause" if self.is_running else f" {KEYS if self.page == 'SOURCE' else PAGE_KEYS}"
        lines.append([(cut(keys, width), "keys")])
        return lines

    def title(self) -> str:
        """Which page, and of which machine."""
        if self.page == "HELP":
            return "KEYS"
        name = next((m["name"] for m in self.machines if m["number"] == self.machine), "")
        wanted = f"  /{self.wanted[self.page]}" if self.wanted.get(self.page) else ""
        return f"{self.page}  machine {self.machine} {name}{f' of {len(self.machines)}' if len(self.machines) > 1 else ''}{wanted}"

    def tabs(self, width: int) -> Line:
        """The names of the pages, the current one marked."""
        line: Line = []
        left = width
        for i, name in enumerate(PAGES):
            words = f" {(i + 1) % 10} {name} " if i < 10 else f" {name} "
            words = words[:left]
            line.append((words, "tab" if name == self.page else "title"))
            left -= len(words)
        return [*line, (" " * left, "title")]

    def sources(self, height: int) -> Iterable[tuple[str, str]]:
        first = min(max(self.cursor - height // 2, 1), max(len(self.source) - height + 1, 1))
        now = self.frames[self.call]["line"] if self.frames and self.frames[self.call].get("source", {}).get("path") == self.path else 0
        breaks = self.breaks.get(self.path or "", ())
        for n in range(first, first + height):
            if n > len(self.source):
                yield "", ""
                continue
            marks = f"{'●' if n in breaks else ' '}{'▶' if n == now else ' '}"
            yield f"{marks}{n:4} {self.source[n - 1].expandtabs(4)}", "now" if n == now else "cursor" if n == self.cursor else ""

    def sides(self) -> list[tuple[str, str]]:
        def named(variables: Iterable[dict]) -> list[tuple[str, str]]:
            return [(f"  {v['name']} = {v['value']}", "") for v in variables]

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
                rows += [(f"  {v['name']} = {v['value']}", "split" if is_split else "")]
                rows += [(f"    {t['name']}: {t['value']}", "split" if t["value"] != v["value"] else "") for t in threads]
        if self.memory and rows[-1][1] == "head":
            rows.append(("  all fields here the same for all", ""))
        return rows


def cut(words: str, width: int) -> str:
    """Makes the text the given width, whatever its original length."""
    words = "".join(c if c.isprintable() else " " for c in words)
    return words[:width - 1] + "…" if len(words) > width else words.ljust(width)


#: Other names that `printed` takes for keys.
NAMES = {"pgup": "page up", "pgdn": "page down", "page-up": "page up", "page-down": "page down", "esc": "escape",
         "shift-tab": "shift tab", "space": " ", "return": "enter"}


def keys_of(words: str) -> list[str]:
    """The keys that a text names: letters and names of keys with spaces between them, as in `n n 3 down enter`. A
    word that begins with a colon is a command up to the next `enter`, or to the end: `:look disk enter 8`."""
    keys: list[str] = []
    command: Optional[list[str]] = None
    for word in words.split():
        if command is not None and word != "enter":
            command.append(word)
        elif command is not None:
            keys += [*" ".join(command), "enter"]
            command = None
        elif word.startswith(":") and len(word) > 1:
            command = [word]
        else:
            keys.append(NAMES.get(word, word))
    return keys + ([*" ".join(command), "enter"] if command is not None else [])


def text_of(drawn: list[Line]) -> str:
    """A drawn screen as plain text."""
    return "\n".join("".join(words for words, _ in line).rstrip() for line in drawn)


def printed(keys: str, width: int = 120, height: int = 40, frames: bool = False, **launch: Any) -> str:
    """The screen as plain text after these keys (see `keys_of`), without a terminal. With `frames`, the screen at the
    beginning and after each key, a line with the key before each. A program that still goes on after 20 seconds is paused."""
    screen = Screen(Client(), **launch)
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


def run(**launch: Any) -> int:
    """Runs in the terminal until `q` is pressed."""
    try:
        import curses
    except ImportError:
        raise ValueError("Python's curses module is required for the TUI; on Windows, install it with `pip install windows-curses`") from None
    screen = Screen(Client(), **launch)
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
                 "frame": curses.A_DIM, "tab": curses.color_pair(2) | curses.A_BOLD}
        window.timeout(50)
        while not screen.is_over:
            height, width = window.getmaxyx()
            window.erase()
            for y, line in enumerate(screen.draw(width, height) if height > 8 and width > 40 else []):
                x = 0
                for words, look in line:
                    # The last letter of the last line would have the terminal scroll.
                    window.addnstr(y, x, words, width - x - (y == height - 1), looks.get(look, 0))
                    x += len(words)
            window.refresh()
            try:
                key = window.get_wch()
            except curses.error:
                key = None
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

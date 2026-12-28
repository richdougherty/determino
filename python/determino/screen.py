"""The debugger in one terminal screen: source, threads, calls, locals, each thread's view of memory, and the console.

Run with `python3 -m determino --screen classes Main`. `Screen` defines what is shown and what keys do without a terminal;
it sends requests as any editor does (`determino.client`)."""
from __future__ import annotations

import pathlib
import re
from typing import Any, Callable, Iterable, Optional

from .client import Client, Refusal

KEYS = "n line  s into  o out  c go  N,C back  b break  t thread  u,d call  : command  ? keys  q quit"
HELP = """\
going on       n  to the next line       s  into calls      o  out of the call     i  one step, an access to memory
               c  go, until a breakpoint                    p  pause               a  the current thread alone: on or off
going back     N  to the line before     I  one step        C  to the last breakpoint before, or the beginning
looking        t  the next thread        u, d  the call's caller, or back           arrows, page up and down: the source
               m  memory: all fields, or only those that threads have differently
breakpoints    b  at the line marked by the cursor; again: none
               :break Class.field  before each write of a field
commands       :  one of the debugger's own, as `:print x`, `:views Main.x`, `:hold 1`, `:can`, `:help`; or an expression
               q  the end"""

#: A line of the screen, in pieces, each with how it is to look.
Line = list[tuple[str, str]]


class Screen:
    """Manages what is shown and what keys do."""

    def __init__(self, client: Client, **launch: Any):
        self.client = client
        self.breaks: dict[str, set[int]] = {}
        self.fields: list[str] = []
        self.console: list[str] = [""]
        self.is_running, self.is_over, self.is_alone, self.all_memory = True, False, False, False
        self.why = "starting"
        self.typed: Optional[str] = None
        self.threads: list[dict] = []
        self.frames: list[dict] = []
        self.at, self.call = 0, 0
        self.locals: list[dict] = []
        self.memory: list[tuple[dict, list[dict]]] = []
        self.path: Optional[str] = None
        self.source: list[str] = []
        self.cursor = 1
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

    def refresh(self) -> None:
        """Requests everything that is shown."""
        self.threads = self.client.request("threads")["threads"]
        self.frames = self.client.request("stackTrace", threadId=self.at)["stackFrames"]
        # The program's own call, if the innermost is one of the JDK's.
        self.call = next((i for i, f in enumerate(self.frames) if "source" in f), 0)
        self.refresh_call()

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
            "b": self.toggle_breakpoint, "a": self.toggle_alone, "m": self.toggle_memory, "?": lambda: self.say(HELP),
            ":": self.start_typing, "up": lambda: self.move_cursor(-1), "down": lambda: self.move_cursor(1),
            "page up": lambda: self.move_cursor(-20), "page down": lambda: self.move_cursor(20),
        }
        try:
            if self.is_running:
                if key == "p":
                    self.client.request("pause", threadId=self.at or 1)
            elif key in steps:
                steps[key]()
            elif key in others:
                others[key]()
        except Refusal as e:
            self.why = str(e)

    def type_key(self, key: str) -> None:
        if key == "enter":
            words, self.typed = self.typed.strip(), None
            if words:
                self.do_command(words)
        elif key == "escape":
            self.typed = None
        elif key == "backspace":
            self.typed = self.typed[:-1]
        elif len(key) == 1:
            self.typed += key

    def start_typing(self) -> None:
        self.typed = ""

    def do_command(self, words: str) -> None:
        self.say(f"> {words}")
        if m := re.fullmatch(r"break ([\w.$]+\.\w+)", words):
            self.fields = [f for f in self.fields if f != m[1]] if m[1] in self.fields else [*self.fields, m[1]]
            self.client.request("setDataBreakpoints", breakpoints=[{"dataId": f, "accessType": "write"} for f in self.fields])
            return self.say(f"before each write of: {', '.join(self.fields) or 'nothing'}")
        frame = {"frameId": self.frames[self.call]["id"]} if self.frames else {}
        try:
            self.say(self.client.request("evaluate", expression=words, context="repl", **frame)["result"])
        except Refusal as e:
            return self.say(str(e))
        # A command that changed something is followed by where the program stands now.
        self.is_running = True
        self.wait(0.05)
        self.is_running = False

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

    def move_cursor(self, by: int) -> None:
        self.cursor = min(max(self.cursor + by, 1), max(len(self.source), 1))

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
        above = height - below - 3
        right = max(width // 3, 24)
        left = width - right - 1
        name = pathlib.Path(self.path).name if self.path else "no source"
        lines: list[Line] = [[(cut(f" {name}", left), "title"), ("│", "frame"), (cut(f" {self.why}", right), "title")]]
        sides = self.sides()[:above]
        for i, source in enumerate(self.sources(above)):
            side = sides[i] if i < len(sides) else ("", "")
            lines.append([(cut(source[0], left), source[1]), ("│", "frame"), (cut(side[0], right), side[1])])
        lines.append([("─" * left + "┴" + "─" * right, "frame")])
        said = self.console if self.console[-1] else self.console[:-1]
        shown = said[-below:]
        lines += [[(cut(f" {words}", width), "console")] for words in shown]
        lines += [[(" " * width, "")] for _ in range(below - len(shown))]
        lines.append([(cut(f":{self.typed}_" if self.typed is not None else " p pause" if self.is_running else f" {KEYS}", width), "keys")])
        return lines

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

        rows = [("Threads", "head")]
        rows += [(f"{'▶' if t['id'] == self.at else ' '} {t['name']}", "now" if t["id"] == self.at else "") for t in self.threads]
        rows.append(("Calls", "head"))
        for i, f in enumerate(self.frames):
            if "source" in f or i == self.call:
                rows.append((f"{'▶' if i == self.call else ' '} {f['name']}:{f['line']}", "now" if i == self.call else ""))
        rows += [("Locals and static fields", "head"), *named(self.locals)]
        rows.append(("Memory, as each thread has it", "head"))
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


def run(**launch: Any) -> int:
    """Runs in the terminal until `q` is pressed."""
    try:
        import curses
    except ImportError:
        raise ValueError("Python's curses module is required for the TUI; on Windows, install it with `pip install windows-curses`") from None
    screen = Screen(Client(), **launch)
    names = {curses.KEY_UP: "up", curses.KEY_DOWN: "down", curses.KEY_PPAGE: "page up", curses.KEY_NPAGE: "page down",
             curses.KEY_BACKSPACE: "backspace", curses.KEY_ENTER: "enter"}
    letters = {"\n": "enter", "\r": "enter", "\x1b": "escape", "\x7f": "backspace", "\b": "backspace"}

    def show(window: Any) -> None:
        curses.curs_set(0)
        curses.use_default_colors()
        for i, colour in enumerate((curses.COLOR_CYAN, curses.COLOR_YELLOW, curses.COLOR_RED, curses.COLOR_GREEN), 1):
            curses.init_pair(i, colour, -1)
        looks = {"title": curses.A_REVERSE, "head": curses.color_pair(1) | curses.A_BOLD, "now": curses.color_pair(2) | curses.A_BOLD,
                 "cursor": curses.A_UNDERLINE, "split": curses.color_pair(3), "keys": curses.A_REVERSE, "console": curses.color_pair(4),
                 "frame": curses.A_DIM}
        window.timeout(50)
        while not screen.is_over:
            height, width = window.getmaxyx()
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

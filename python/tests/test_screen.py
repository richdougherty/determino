"""The debugger on one screen: what is seen after which keys. The terminal itself is only in the last test."""
import importlib
import inspect
import os
import re
import select
import subprocess
import sys
import tempfile
import time
import unittest

from support import CLASSES, GUESTS, environment

import determino
from determino.client import Client
from determino.screen import Screen, keys_of, printed

DEBUGGED = GUESTS / "debugged"


class Keys(unittest.TestCase):
    def screen(self, main="shop.Till", **launch):
        client = Client()
        self.addCleanup(client.close)
        self.it = Screen(client, **{"mainClass": main, "classPath": str(DEBUGGED / "files"), "sourcePaths": [str(DEBUGGED)], **launch})

    def after(self, *keys):
        """Keys, or whole commands that begin with a colon, or a text to find that begins with a slash."""
        for k in keys:
            for one in [*k, "enter"] if k.startswith((":", "/")) else [k]:
                self.it.key(one)
            self.it.wait()
        drawn = self.it.draw(140, 50)
        self.assertEqual({(len(drawn), sum(len(w) for w, _ in line)) for line in drawn}, {(50, 140)})
        return "\n".join("".join(w for w, _ in line) for line in drawn)

    def drawn(self, width, height):
        """The screen at another size, as text."""
        return "\n".join("".join(w for w, _ in line) for line in self.it.draw(width, height))

    def test_the_line_of_keys_fits_on_each_page(self):
        self.screen()
        for key in ["1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "tab", "tab", "tab", "k", "D", "F"]:
            self.it.key(key)
            for width in (100, 120):
                last = self.drawn(width, 24).splitlines()[-1]
                self.assertRegex(last, r"\? keys  q quit *$", (key, width))
                self.assertNotIn("…", last, (key, width))
        # The page's own keys come first, and the commonest of the others while there is room.
        self.assertRegex(self.after("1").splitlines()[-1], r"^ n next  s into  o out  c continue  i step ")
        self.assertRegex(self.after("5").splitlines()[-1], r"^ enter objects, fields ")
        self.assertRegex(self.drawn(60, 24).splitlines()[-1], r"^ enter objects, fields .*\? keys  q quit *$")

    def test_the_pages_names_fit_in_a_narrow_terminal(self):
        self.screen()
        first = self.drawn(140, 24).splitlines()[0]
        self.assertNotIn("…", first)
        self.assertIn(" 0 STATE CLASSES CLOCK CONSOLE FINDINGS TIMELINE PROFILE ", first)
        # Narrower still, the pages without a key of their own are behind `tab`.
        self.assertRegex(self.drawn(100, 24).splitlines()[0], r" 0 STATE tab: more *$")
        self.after("tab", "tab", "tab", "tab", "tab", "tab", "tab", "tab", "tab", "tab")
        self.assertRegex(self.drawn(100, 24).splitlines()[0], r" 0 STATE CLASSES tab *$")

    def test_the_keys_fit_one_screen_in_groups(self):
        self.screen()
        self.it.key("?")
        shown = self.drawn(100, 24)
        self.assertNotIn("…", shown)
        groups = [line[1:].split()[0] for line in shown.splitlines()[2:] if line[1:2].strip()]
        self.assertEqual(groups[:6], ["RUN", "REVERSE", "VIEW", "BREAKPOINTS", "FAULTS", "OTHER"])
        self.assertIn("q  quit", shown)
        self.assertIn(" KEYS  line 1 of 20 ", shown)

    def test_a_text_to_find_is_one_key_of_a_printed_session(self):
        self.assertEqual(keys_of("n /Till enter :print x"), ["n", "/", "T", "i", "l", "l", "enter", ":", *"print x", "enter"])
        self.assertEqual(keys_of("4 / enter n"), ["4", "/", "enter", "n"])

    def test_a_breakpoint_of_a_command_is_marked_at_its_line(self):
        self.screen()
        shown = self.after(":break Till.pay", ":break Till:17")
        self.assertRegex(shown, r"\n● +14 +long before = balance;")
        self.assertRegex(shown, r"\n● +17 +names\.add\(who\);")
        self.assertNotRegex(self.after(":delete 0"), r"● +14 ")
        self.assertRegex(self.after(), r"● +17 ")

    def test_memory_is_the_programs_own_and_the_jdks_on_a_key(self):
        self.screen()
        shown = self.after("n", "n", "n", "s", "n", "n", "4")
        self.assertLess(len(self.it.rows["MEMORY"]), 40)
        self.assertRegex(shown, r"\n STATIC FIELDS  of the program's classes *\n   shop\.Till\.opened = 1 ")
        self.assertRegex(shown, r"\n OBJECTS  that the locals of main and the static fields lead to *\n")
        self.assertRegex(shown, r"\n   shop\.Till@\d+\.coins = int\[\]@\d+ ")
        self.assertRegex(shown, r"\n   int\[\]@\d+ = \[1, 2, 5\] ")
        self.assertNotIn("java.lang.Thread.MAX_PRIORITY", "\n".join(r[0] for r in self.it.rows["MEMORY"]))
        self.after("J")
        self.assertGreater(len(self.it.rows["MEMORY"]), 10_000)
        self.assertIn("  java.lang.Thread.MAX_PRIORITY = 10", [r[0] for r in self.it.rows["MEMORY"]])
        self.after("J")
        self.assertLess(len(self.it.rows["MEMORY"]), 40)

    def test_the_objects_of_a_class_and_the_fields_of_one(self):
        self.screen()
        self.after("n", "n", "n", "5", "/shop.Till")
        self.it.lines["HEAP"] = next(i for i, r in enumerate(self.it.rows["HEAP"]) if r[0].endswith(" shop.Till"))
        shown = self.after("enter")
        self.assertRegex(shown, r"\n OBJECTS  of shop\.Till: 1 *\n")
        made = r'>\+ shop\.Till@\d+  made by 0/0/0 "main" at shop\.Till\.main:30, step \d+ *\n'
        self.assertRegex(shown, made)
        shown = self.after("enter")
        self.assertRegex(shown, made.replace(r">\+", ">-") + r" +names = <java\.util\.ArrayList@\d+> *\n +balance = 0 *\n")
        self.assertRegex(self.after("enter"), made + r" *\n")
        # Back at the classes, on the line that was left.
        self.assertRegex(self.after("escape"), r"\n>.* shop\.Till *\n")

    def test_a_thread_that_has_not_begun_says_so_and_steps_to_its_first_line(self):
        self.screen("Buffers", memory="x86", classPath=CLASSES, sourcePaths=[str(GUESTS)])
        # The class has line numbers and does not name its file: the file is found by the class's name.
        self.assertRegex(self.after("n", "n", "n", "n"), r"\n Buffers\.java .*\n(.*\n)* ▶  17 +a\.join\(\);")
        shown = self.after("t")
        self.assertIn("  |  Thread-0 not begun yet  |  next: begins", shown)
        self.assertRegex(self.after("2"), r"0/0/1 +Thread-0 +RUNNABLE +0 +not begun yet")
        self.assertRegex(self.after("3"), r"0/0/1 +Thread-0 +not begun yet")
        # A line on, it is in its own code: the JDK's code before that has no source to show.
        self.assertRegex(self.after("1", "a", "n"), r"\n ▶   8 +x = 1;")
        self.assertRegex(self.after("n"), r"\n ▶   9 +ra = y;")

    def test_a_step_into_the_jdk_goes_on_to_the_programs_next_line(self):
        self.screen()
        self.after(":until shop.Till:17")
        self.assertRegex(self.after("s"), r"\n ▶  18 ")
        # One instruction at a time goes into it all the same.
        self.assertRegex(self.after("N", *["i"] * 12), r"  \|  main at java\.util\.\S+:\d+  \|  ")

    def test_back_to_a_breakpoint_without_one_is_back_to_the_beginning_of_main(self):
        self.screen()
        self.assertRegex(self.after("n", "n", "n", "C"), r"\n ▶  29 +opened\+\+;")
        self.assertIn("▶ shop.Till.main:29", self.after())

    def test_going_back_further_than_the_beginning_says_so(self):
        self.screen()
        self.assertIn("already at the start of the session", self.after("backspace"))
        # A command that is refused leaves already at the start of the session either.
        self.assertIn("no link is cut", self.after(":heal"))
        self.assertIn("already at the start of the session", self.after("backspace"))
        self.assertRegex(self.after("n", ":heal", "backspace"), r"\n ▶  29 ")

    def test_a_part_with_nothing_in_it_says_none(self):
        self.screen()
        self.assertRegex(self.after("9"), r"\n [A-Z ]+\n   none *\n")
        # And the console has only the room that it needs while nothing has been said.
        self.assertEqual(self.drawn(100, 24).splitlines()[-5][:3], "───")
        self.after(":print 1", ":print 2", ":print 3", ":print 4")
        self.assertEqual(self.drawn(100, 24).splitlines()[-9][:3], "───")

    def test_a_long_run_counts_its_steps_and_is_paused(self):
        self.screen("Waits", args="spins")
        self.it.key("c")
        end = time.monotonic() + 120
        while self.it.progress <= self.it.steps_before and time.monotonic() < end:
            self.it.wait(0.1)
        self.assertRegex(self.it.status(), r"^running: \d+ steps so far$")
        self.it.key("escape")
        self.it.wait()
        self.assertRegex(self.it.status(), r"^paused after \d+ steps  \|  main at Waits\.main:17$")
        # One move back is before the whole run.
        self.assertRegex(self.after("backspace"), r"\n ▶  17 ")
        self.assertLess(self.it.steps_done, 1000)

    def test_the_state_names_a_part_as_an_operating_system_does(self):
        self.screen()
        shown = self.after("0", "enter", "down", "enter")
        self.assertRegex(shown, r"\+ open \(open_files\): \d+ entr")

    def test_each_command_that_is_installed_can_be_called(self):
        scripts = re.findall(r'^([\w-]+) = "([\w.]+):(\w+)"$', (GUESTS.parent.parent / "python" / "pyproject.toml").read_text(encoding="utf-8"), re.M)
        self.assertIn(("determino", "determino.debugger", "command"), scripts)
        for _, module, function in scripts:
            # It is called without arguments, and reads the command line itself.
            inspect.signature(getattr(importlib.import_module(module), function)).bind()

    def test_a_text_is_found_on_a_page_whose_lines_are_chosen_from(self):
        self.screen()
        # On the source, and on a list, the cursor goes to the next line that has it, and round again.
        self.after("/pay")
        self.assertEqual(self.it.cursor, 32)
        self.after("/pay")
        self.assertEqual(self.it.cursor, 34)
        self.after("/pay", "/pay")
        self.assertEqual(self.it.cursor, 6)
        self.assertIn("no line here has nothing like it  |", self.after("/nothing like it"))
        shown = self.after("F", "/power")
        self.assertRegex(shown, r"\n>  power 0 +power failure")
        self.assertRegex(shown, r"\n   kill 0/0 ")
        self.assertRegex(self.after("escape", "0", "/outside"), r"\n> +outside: ")

    def test_it_begins_at_main_and_steps(self):
        self.screen()
        self.assertRegex(self.after(), r"▶  29 +opened\+\+;.*")
        self.assertRegex(self.after("n"), r"▶  30 ")
        self.assertIn("opened = 1", self.after())
        self.assertIn("▶ shop.Till.pay:14", self.after("n", "n", "s"))
        self.assertIn('who = "main"', self.after())
        self.assertRegex(self.after("u"), r"▶  32 ")
        self.assertRegex(self.after("d", "N"), r"▶  32 ")

    def test_breakpoints_forwards_and_back(self):
        self.screen()
        self.after("s")
        [self.it.key("up") for _ in range(30 - 15)]
        self.assertRegex(self.after("b"), r"● +15 ")
        self.assertIn("before = 0", self.after("c"))
        self.assertIn("before = 1", self.after("c", "c"))
        self.assertIn("before = 0", self.after("C"))
        # Without it the program goes on to its exception.
        self.assertRegex(self.after("b", "c"), r"▶  40 ")
        self.assertIn("negative: -1", self.after())
        self.assertIn("The program has ended", self.after("c"))

    def test_a_command_and_a_field(self):
        self.screen()
        self.assertIn("in memory  0", self.after(":views shop.Till.opened"))
        self.assertIn("no local variable", self.after(":print nothing"))
        self.assertIn("shop.Till has no method opened; it is a field: `watch shop.Till.opened`", self.after(":break shop.Till.opened"))
        self.assertIn("0 store shop.Till.opened", self.after(":watch shop.Till.opened"))
        self.assertIn(" breakpoint: store shop.Till.opened  |  main at shop.Till.main:29  |  next: store shop.Till.opened = 1", self.after("c"))

    def test_a_wrong_name_is_refused_with_those_near_it(self):
        self.screen()
        self.assertIn("unknown command 'wach'; near matches: watch, catch", self.after(":wach shop.Till.opened"))
        self.assertIn("shop.Till has no field opned; near matches: opened", self.after(":watch shop.Till.opned"))
        self.assertIn("class shop.Tull is not loaded or on the class path; near matches: shop.Till", self.after(":break shop.Tull.pay"))
        self.assertIn("unknown command 'prnt'; near matches: print", self.after(":prnt who"))
        # A class of the JDK that is not loaded yet is taken as it is, and that is said.
        self.assertIn("java.util.concurrent.Phaser is not loaded yet", self.after(":break Phaser.register"))

    def test_an_exception_is_stopped_before_by_its_class(self):
        self.screen()
        self.assertIn("catch IllegalArgumentException", self.after(":catch IllegalArgumentException"))
        stopped = self.after("c")
        self.assertIn(" exception: ", stopped)
        self.assertIn("main at shop.Till.refuses:22", stopped)
        self.assertIn("no breakpoints", self.after(":catch off"))

    def test_a_local_and_a_field_get_other_values(self):
        self.screen()
        self.after("n", "n", "n", "s")
        self.assertIn('who = "nobody"', self.after(':set who = "nobody"'))
        self.assertIn("amount = 7", self.after(":set amount = 7"))
        self.assertIn("1000", self.after(":set this.balance = 1000"))
        self.assertIn("before = 1000", self.after("n"))
        self.assertIn("coins[1]", self.after(":set this.coins[1] = 50", ":print this.coins"))
        self.assertIn("[1, 50, 5]", self.after())
        for wrong, why in {"amount = 3000000000": "amount is int, cannot be 3000000000", "amount = true": "cannot be true",
                           "who = 3": "who is java.lang.String, cannot be 3", "this.names = this": "cannot be one of shop.Till",
                           "this.coins[3] = 1": "nothing is there: 3", "nothing = 1": "is not a local"}.items():
            self.assertIn(why, self.after(f":set {wrong}"), wrong)
        self.assertIn("1000", self.after(":print this.balance"))

    def test_a_field_that_threads_have_differently_is_shown(self):
        self.screen("Waits", memory="x86", args="spins")
        # Its store waits in the processor's buffer: only for a volatile one it wouldn't.
        self.assertIn("  same value in all threads ", self.after())
        self.assertRegex(self.after("m"), r"ready = 0 *\n(.|\n)*main: 0")

    def test_a_program_that_goes_on_is_paused(self):
        self.screen("Waits", args="spins")
        self.it.key("c")
        self.assertIn("p pause", "".join(w for w, _ in self.it.draw(100, 30)[-1]))
        self.it.key("p")
        self.assertIn("Waits.main:17", self.after())

    def test_each_page_shows_its_part_of_the_machine(self):
        self.screen()
        shown = {key: self.after(key) for key in "234567890"}
        for key, words in {"2": ["THREADS  machine 0 m0", "MACHINES", "machine 0 m0: ", "shop.Till.main:29", "LOCKS", "STACK of 0/0/0 main"],
                           "3": ["STEPS  machine 0 m0", " THREADS", ">0/0/0 "], "4": ["PROCESSORS", "memory model plain", "STORES", "STATIC FIELDS", "shop.Till.opened = 0"],
                           "5": ["bytes used", "java.lang.String"], "6": ["0 methods compiled"],
                           "7": ["pid 1, java shop.Till (HotSpot, JDK ", "fd 1: open file 0, Console"],
                           "8": ["/app/shop/Till.class: "], "9": ["NETWORK  machine 0 m0"], "0": ["+ machines: 1 entry"]}.items():
            for expected in words:
                self.assertIn(expected, shown[key], key)
        self.assertIn("COLLECTABLE", self.after("5", "end"))
        self.assertIn("java.lang.Object: initialized", self.after("0", "tab"))
        self.assertIn(" Hz", self.after("tab"))
        self.assertIn("LOG", self.after("tab"))
        self.assertIn("none found in this run", self.after("tab"))
        self.assertRegex(self.after("tab"), r"main +#")
        self.assertRegex(self.after("tab"), r"ALL THREADS: [\d,]+ steps")
        self.assertRegex(self.after("tab"), r"▶  29 +opened\+\+;.*")
        self.assertIn("PROFILE  machine 0 m0", self.after("shift tab"))
        self.assertIn("1-9, 0  pages SOURCE to STATE", self.after("?"))
        self.assertIn("PROFILE  machine 0 m0", self.after("?"))

    def test_the_program_is_stepped_from_any_page(self):
        self.screen()
        found = self.after("4", "n", "/shop.Till.opened")
        self.assertIn("MEMORY  machine 0 m0  /shop.Till.opened  line 1 of 5", found)
        self.assertIn("*  shop.Till.opened = 1", found)
        # Back before the store.
        self.assertIn("*  shop.Till.opened = 0", self.after("N"))
        self.assertIn("shop.Till.opened = 1", self.after("n"))
        # The JDK's own values are there when they are asked for.
        self.assertNotIn("java.lang.Thread.MAX_PRIORITY = 10", self.after("/"))
        self.assertIn("java.lang.Thread.MAX_PRIORITY = 10", self.after("J", "/MAX_PRIORITY"))
        self.after("J", "/")
        self.assertRegex(self.after("2", "n"), r">▶ +0/0/0 +main +RUNNABLE +0 +shop.Till.main:31")
        self.assertRegex(self.after("n", "s"), r"   shop.Till.pay:14 *\n   shop.Till.main:32")
        self.assertIn(">  network: ", self.after("end"))
        self.assertRegex(self.after("home"), r">  +ID +NAME +STATE +WAITS ON +HELD BY +STORES +AT")

    def test_a_step_is_chosen_with_the_cursor(self):
        self.screen("Buffers", memory="x86", classPath=CLASSES)
        waiting = "queued in thread 1's store buffer: Buffers.x = 1"
        self.assertIn(waiting, self.after(":begin Thread-0", ":until load Buffers.y", "4"))
        self.assertIn(", 1 stores in store buffer", self.after())
        steps = self.after("3")
        # The steps of threads, each with its thread's name, and below them those of the machine's parts.
        self.assertRegex(steps, r" THREADS *\n>0/0/1 +Thread-0 +at Buffers\.lambda\$main\$0:9: load Buffers\.y")
        self.assertRegex(steps, r"\n STORES .*\n drain 0/0/1 +Buffers.x = 1")
        self.assertEqual([s["step"] for s in self.it.steps][:2], ["0/0/1", "drain 0/0/1"])
        # The cursor goes over the headings.
        self.assertRegex(self.after("down", "down"), r"\n>drain 0/0/1 +Buffers.x = 1")
        self.assertRegex(self.after("down", "up", "up", "up", "down", "down"), r"\n>drain 0/0/1 +Buffers.x = 1")
        steps = self.after("enter")
        self.assertIn("> execute drain 0/0/1", steps)
        self.assertNotIn("drain 0/0/1 ", steps.replace("> execute drain 0/0/1 ", "").replace("did: drain 0/0/1 ", ""))
        self.assertIn("  |  did: drain 0/0/1 Buffers.x = 1  |  ", steps)
        # The step is gone: the cursor is on the nearest one that is left.
        self.assertRegex(steps, r"\n>0/0/2 +Thread-1 +not begun yet")
        # A thread has a next step after this one, and the cursor stays on it.
        self.assertRegex(self.after("enter"), r"\n>0/0/2 +Thread-1 +\S.*\n(.*\n)* > execute 0/0/2 *\n")
        self.assertNotIn(waiting, self.after("4"))
        # And back, as after any other command.
        self.assertIn(waiting, self.after(":back", ":back"))

    def test_the_tree_of_the_state_opens_and_closes(self):
        self.screen()
        self.assertIn(">+ machines: 1 entry", self.after("0"))
        self.assertRegex(self.after("enter"), r">- machines: 1 entry .*\n   \+ 0: \d+ entries")
        opened = self.after("down", "right")
        self.assertRegex(opened, r">  - 0: \d+ entries")
        self.assertIn('       name: "m0"', opened)
        self.assertRegex(opened, r"     \+ counter: 4 entries")
        # A line of what is open: left goes to the line that it is in, and then closes that.
        self.assertRegex(self.after("down", "down", "left"), r">  - 0: \d+ entries")
        self.assertNotIn("name:", self.after("left"))
        self.assertIn(">+ machines: 1 entry", self.after("left", "left"))
        # A line that has nothing in it says its value below.
        self.assertIn(" null", self.after("end", "enter").split("─" * 140)[1])

    def test_of_a_long_list_the_tree_shows_a_hundred_and_then_more(self):
        self.screen()
        jvm = "machines/0/processes/0/program/Jvm"
        self.it.open |= {jvm[:n] for n in range(len(jvm) + 1) if jvm[n:n + 1] in ("/", "")} | {f"{jvm}/objects"}
        self.after("0")
        at = self.it.nodes.index(("more", f"{jvm}/objects"))
        before = len(self.it.nodes)
        self.assertEqual(self.it.nodes[at - 1], ("open", f"{jvm}/objects/99"))
        self.assertRegex(self.it.rows["STATE"][at][0], r"\.\.\. \d+ more: enter shows the next 100")
        self.it.lines["STATE"] = at
        self.after("enter")
        self.assertEqual(len(self.it.nodes), before + 100)
        self.assertEqual(self.it.nodes[at + 99], ("open", f"{jvm}/objects/199"))
        self.it.lines["STATE"] = at + 99
        self.assertRegex(self.after("enter", "down"), r" ( +)- 199:.*\n>\1    at: \d+")

    def test_another_machine_is_looked_at(self):
        w = determino.World()
        w.java(str(DEBUGGED / "files"), "shop.Till", name="till")
        w.java(CLASSES, "Buffers", name="other", memory="x86")
        with tempfile.TemporaryDirectory() as directory:
            path = os.path.join(directory, "two")
            w.save(path)
            self.screen(session=path)
        self.assertIn("THREADS  machine 0 till of 2", self.after("2"))
        self.assertIn("machine 1 other: ", self.after())
        other = self.after("M")
        self.assertIn("THREADS  machine 1 other of 2", other)
        self.assertRegex(other, r">▶ +1/0/0 +main +RUNNABLE")
        self.assertIn("memory model x86", self.after("4"))
        # Its thread is the current one, and goes on.
        self.assertIn("▶ 1: main", self.after("1"))
        self.after("s")
        self.assertIn("MEMORY  machine 1 other of 2", self.after("4"))
        self.assertIn("memory model plain", self.after(":machine 0"))
        self.assertIn("there is no machine 2", self.after(":machine 2"))
        self.assertIn("MEMORY  machine 1 other of 2", self.after("M"))
        self.assertIn("MEMORY  machine 0 till of 2", self.after("M"))

    def test_why_nothing_goes_on_is_said_and_the_table_of_threads_shows_who_waits_for_whom(self):
        self.screen("Embrace", classPath=CLASSES)
        ended = self.after("c")
        self.assertIn(' deadlock: 0/0/1 "left-first", 0/0/2 "right-first" are waiting for each other  |  left-first at Embrace.lambda$main$1:', ended)
        table = self.after("2")
        self.assertRegex(table, r">▶ +0/0/1 +left-first +BLOCKED +java.lang.Object@(\d+) +0/0/2 right-first +0 +Embrace.lambda\$main\$1:\d+")
        self.assertRegex(table, r"\n\*? +0/0/2 +right-first +BLOCKED +java.lang.Object@\d+ +0/0/1 left-first +0 +Embrace")
        self.assertRegex(table, r" STACK of 0/0/1 left-first  next: lock java.lang.Object@\d+ *\n   Embrace.lambda\$main\$1:")
        # The stack is that of the thread under the cursor, and Enter makes that thread the current one.
        other = self.after("down")
        self.assertRegex(other, r">  +0/0/2 +right-first")
        self.assertIn(" STACK of 0/0/2 right-first", other)
        self.assertRegex(self.after("enter"), r">▶ +0/0/2 +right-first")
        self.assertIn("  |  right-first at Embrace.lambda$main$0:", self.after())
        self.assertIn("0/0/1 \"left-first\" BLOCKED on java.lang.Object@", self.after(":why"))
        # A held thread is marked.
        self.assertRegex(self.after(":hold left-first"), r"left-first +BLOCKED \(held\)")

    def test_the_line_of_the_cursor_is_run_to_and_gone_back_to(self):
        self.screen()
        [self.it.key("down") for _ in range(32 - 29)]
        at_32 = self.after("r")
        self.assertRegex(at_32, r"▶  32 ")
        self.assertNotIn("●", at_32)
        self.assertEqual(self.it.breaks.get(self.it.path, set()), set())
        [self.it.key("up") for _ in range(32 - 30)]
        self.assertRegex(self.after("R"), r"▶  30 ")
        # A line without code is refused.
        self.assertIn("no code at or after cursor line", self.after("end", "r"))
        [self.it.key("up") for _ in range(42 - 30)]
        # A breakpoint that was there before is there afterwards.
        self.after("b")
        [self.it.key("down") for _ in range(2)]
        self.assertRegex(self.after("r"), r"▶  32 ")
        self.assertEqual(self.it.breaks[self.it.path], {30})

    def test_the_last_move_is_undone_whichever_key_made_it(self):
        self.screen()
        self.assertRegex(self.after("n", "n"), r"▶  31 ")
        self.assertRegex(self.after("backspace"), r"▶  30 ")
        self.assertRegex(self.after("c", "U"), r"▶  30 ")
        one = self.after("i")
        self.assertIn("  |  did: own ", one)
        self.assertRegex(self.after("U", ":step", "U", "U"), r"▶  29 ")

    def test_moments_are_kept_and_gone_back_to(self):
        self.screen()
        self.assertIn("none: K saves one", self.after("k"))
        self.assertIn("kept as 1", self.after("escape", "n", "K"))
        self.after("n", ":keep later")
        steps = self.it.steps_done
        kept = self.after("n", "k")
        self.assertRegex(kept, rf" SNAPSHOTS  now at step \d+ *\n>1 +after \d+ steps *\n later +after {steps} steps")
        # Back at a kept moment, the list closes and the source shows where that is.
        self.assertRegex(self.after("down", "enter"), r"▶  31 ")
        self.assertEqual(self.it.steps_done, steps)
        self.assertRegex(self.after("k", "up", "enter"), r"▶  30 ")

    def test_the_thread_before_and_the_next_one_are_chosen(self):
        self.screen("Embrace", classPath=CLASSES)
        self.after("c")
        self.assertIn("  |  right-first at ", self.after("t"))
        self.assertIn("  |  left-first at ", self.after("T"))
        # The thread that left `main` waits for the two to end.
        self.assertIn("  |  DestroyJavaVM at the JVM's end  |  next: last", self.after("T"))
        # What is typed without a call to name is about the current thread.
        self.assertIn("*0/0/0 DestroyJavaVM", self.after(":threads"))
        self.assertIn("*0/0/2 right-first", self.after("T", ":threads"))

    def test_lines_that_the_last_move_changed_are_marked(self):
        self.screen()
        self.assertNotIn("│*", self.after())
        self.assertIn("│* opened = 1", self.after("n"))
        self.assertNotIn("│* opened = 1", self.after("n"))
        # In the loop again: only `i` is another than at the stop before.
        shown = self.after("n", "n", "n")
        self.assertIn("│* i = 1", shown)
        self.assertIn("│  args = ", shown)
        # In the call the store to the balance is the last move, and MEMORY beside the source marks the field.
        shown = self.after("s", "n", "n", "m")
        self.assertIn("│* balance = 1", shown)
        self.assertIn("│  amount = 1", shown)
        self.assertRegex(self.after("4", "/Till@"), r"\n\*  shop\.Till@\d+\.balance = 1 ")
        self.assertRegex(self.after("0"), r"\n\*  outside: \[\d+")
        # Undone, the move before is the last one: it stored nothing.
        self.assertNotIn("│* balance", self.after("1", "backspace"))
        # A thread that is new is marked in the table, and the classes that have new objects on HEAP.
        shown = self.after(":until shop.Till:36", "2")
        self.assertRegex(shown, r"\n\*   0/0/1 +other +RUNNABLE")
        shown = self.after("5")
        self.assertRegex(shown, r"\n\*  process 0/0: \d+ bytes used")
        self.assertRegex(shown, r"\n\*  +\d+ +\d+ +java\.lang\.String *\n")
        self.assertRegex(shown, r"\n   +\d+ +\d+ +char\[\] *\n")

    def test_the_list_of_changes_and_who_made_them(self):
        self.screen()
        self.assertIn("no command has changed anything yet", self.after("D"))
        shown = self.after("D", "n", "n", "n", "n", "n", "s", "n", "n", "D")
        self.assertRegex(shown, r"\n CHANGES  since the last command, \d+ steps  line 1 of 4 ")
        stored = r'shop\.Till@\d+\.balance = 1 \(was 0\)'
        self.assertRegex(shown, r'\n>MEMORY *\n   ' + stored + r'  by 0/0/0 "main" at shop\.Till\.pay:15, step \d+ *\n THREADS *\n')
        self.assertRegex(shown, r"\n   0/0/0 main: shop\.Till\.pay:15 -> shop\.Till\.pay:17 *\n")
        # Enter on a value says who stored it, and the same command says so of any field.
        self.assertRegex(self.after("down", "enter"), r'\n ' + stored + r': stored by 0/0/0 "main" at shop\.Till\.pay:15, step \d+ *\n')
        self.assertRegex(self.after(":who this.balance"), r'\n this\.balance = 1: stored by 0/0/0 "main" at shop\.Till\.pay:15, step ')
        self.assertRegex(self.after(":born this"), r'\n <shop\.Till@\d+>: made by 0/0/0 "main" at shop\.Till\.main:30, step ')
        # A tag is shown with the object wherever its address is.
        shown = self.after(":tag this first", "D", "1")
        self.assertRegex(shown, r"│  this = shop\.Till@\d+ \(first\) ")
        self.assertRegex(self.after("D"), r"\n[> ]  shop\.Till@\d+ \(first\)\.balance = 1 \(was 0\)")
        # Back a line, the list says what is as it was: and escape leaves it.
        self.assertRegex(self.after("N"), r", \d+ steps back  line .*\n(.*\n)*[> ] +shop\.Till@\d+ \(first\)\.balance = 0 \(was 1\)")
        self.assertRegex(self.after("escape"), r"▶  15 ")

    def test_new_objects_are_listed_with_where_they_were_made(self):
        self.screen()
        self.assertRegex(self.after(":until shop.Till:35", "D"), r"\n[> ]OBJECTS *\n")
        at = next(i for i, r in enumerate(self.it.row_changes) if r["kind"] == "object" and "java.lang.Thread@" in r["text"])
        self.it.lines["CHANGES"] = at
        shown = self.after("enter")
        made = r'new java\.lang\.Thread@\d+XX0/0/0 "main" at shop\.Till\.main:34, step \d+'
        self.assertRegex(shown, r"\n>  " + made.replace("XX", "  by "))
        self.assertRegex(shown, r"\n " + made.replace("XX", ": made by "))

    def test_without_observing_nobody_is_named(self):
        self.screen(observe=False)
        self.assertIn("this.balance = 0: not recorded: `trace on` records from now on", self.after("n", "n", "n", "s", ":who this.balance"))
        self.assertRegex(self.after(":until shop.Till:36", "n", "D"), r"balance = 103 \(was 3\) *\n")
        # Switched on, it notes what is done from then on, also when that is done again.
        self.assertRegex(self.after("escape", ":observe on", "N", "n", "D"), r'balance = 103 \(was 3\)  by 0/0/0 "main" at shop\.Till\.pay:15, step ')

    def test_the_thread_that_left_main_is_shown_as_a_jvm_shows_it(self):
        self.screen("Embrace")
        shown = self.after("c", "2")
        self.assertRegex(shown, r"0/0/0 +DestroyJavaVM +RUNNABLE +0 +the JVM's end *\n")
        self.assertRegex(shown, r"0/0/1 +one +BLOCKED +java\.lang\.Object@\d+ +0/0/2 two +0 +Embrace\.takes:13")
        self.assertRegex(self.after("1"), r"│[▶ ] DestroyJavaVM")

    def test_a_fault_is_chosen_from_the_list_and_undone(self):
        self.screen()
        faults = self.after("n", "F")
        self.assertIn(" FAULTS  available now  line 2 of ", faults)
        # A machine with Windows has no signal.
        self.assertRegex(faults, r"PROCESS  .*\n(. +signal 0/0/15 +\S.*\n)?. +kill 0/0 +\S.*\n MACHINE  .*\n +power 0 +power failure")
        self.it.lines["FAULTS"] = [f and f["step"] for f in self.it.row_faults].index("kill 0/0")
        killed = self.after("enter")
        # The status line says what was done, and the list is of what can be done now.
        self.assertRegex(killed, r"\|  did: kill 0/0 the process is killed \(SIGKILL\)")
        self.assertRegex(killed, r" FAULTS .* line 2 of 2 .*\n MACHINE  .*\n> +power 0 ")
        self.assertEqual(self.it.threads[0]["name"], "main")
        back = self.after("backspace")
        self.assertRegex(back, r"\n.? +kill 0/0 +\S")
        self.assertIn("did: power 0 power failure", self.after("end", "enter"))
        self.assertRegex(self.after("backspace", "F"), r"▶  30 ")
        self.assertIn("F  FAULTS: list the faults that can be injected", self.after("?", "end"))

    def test_cut_links_and_packets_on_their_way_are_on_the_page_of_the_network(self):
        w = determino.World()
        for name in ("m0", "m1"):
            w.java(CLASSES, "Machines", arguments=["datagram"], name=name)
        w.lossy = True
        w.partition([w.machines[0]], [w.machines[1]])
        w.run(hold=["time"])
        with tempfile.TemporaryDirectory() as directory:
            path = os.path.join(directory, "two")
            w.save(path)
            self.screen(session=path)
        network = self.after("9")
        self.assertRegex(network, r".LINKS AND PACKETS *\n +link 0 m0 to 1 m1: cut *\n +link 1 m1 to 0 m0: cut *\n +packet 1, machine 1 to 0: .*held by the cut link")
        self.assertRegex(network, r"\n SOCKETS *\n +socket \d+: ")
        self.assertNotIn("travelling: ", network)
        # A link that is mended is marked as changed, and so is the packet that it no longer holds.
        mended = self.after(":heal")
        self.assertIn("mended 2 links: 0/1, 1/0", mended)
        self.assertRegex(mended, r"\n\*  link 0 m0 to 1 m1: open *\n\*  link 1 m1 to 0 m0: open *\n\*  packet 1, machine 1 to 0: [^,]*\n")
        faults = self.after("F")
        self.assertRegex(faults, r"NETWORK  .*\n> +lose 1 +from ")
        self.assertRegex(self.after("enter"), r"\|  did: lose 1 from ")
        lost = self.after("9")
        self.assertEqual(("packet 1," in lost, "packet 2," in lost), (False, True))
        self.assertIn("cut 2 links: 0/1, 1/0", self.after(":partition 0 1"))
        self.assertRegex(self.after(), r"\n\*  link 0 m0 to 1 m1: cut")
        self.assertRegex(self.after("8"), r".UNSYNCED WRITES *\n +every write is on disk at once")

    def test_keys_are_named_in_a_line_of_text(self):
        self.assertEqual(keys_of("n n 3 down enter :look disk"), ["n", "n", "3", "down", "enter", *":look disk", "enter"])
        self.assertEqual(keys_of(":state machines/0 2 enter 8 pgdn shift-tab"),
                         [*":state machines/0 2", "enter", "8", "page down", "shift tab"])
        self.assertEqual(keys_of(": enter"), [":", "enter"])

    def test_the_screen_is_printed_without_a_terminal(self):
        given = ["-cp", str(DEBUGGED / "files"), "--source", str(DEBUGGED), "shop.Till"]
        p = subprocess.run([sys.executable, "-m", "determino", "--print", "--size", "100x30", "--keys", "n n 3 :state machines/0/name",
                            *given], capture_output=True, text=True, encoding="utf-8", env=environment())
        self.assertEqual((p.returncode, p.stderr), (0, ""))
        lines = p.stdout.splitlines()
        self.assertEqual((len(lines), max(map(len, lines))), (30, 100))
        self.assertIn(" STEPS  machine 0 m0  line 2 of 2", lines[1])
        self.assertRegex(lines[3], r">0/0/0 +main +\S")
        self.assertIn(' "m0"', lines)
        # A line that the last move changed has a mark before it.
        p = subprocess.run([sys.executable, "-m", "determino", "--print", "--size", "100x30", "--keys", "n n n n n", *given],
                           capture_output=True, text=True, encoding="utf-8", env=environment())
        self.assertEqual((p.returncode, p.stderr), (0, ""))
        self.assertIn("│* i = 1", p.stdout)
        # Observing is on, unless the command line says otherwise: to the screen, and to the line debugger.
        for more, said in (([], "tracing is on"), (["--no-observe"], "tracing is off")):
            p = subprocess.run([sys.executable, "-m", "determino", "--print", "--size", "100x30", "--keys", ":observe", *more, *given],
                               capture_output=True, text=True, encoding="utf-8", env=environment())
            self.assertEqual((p.returncode, p.stderr), (0, ""))
            self.assertIn(f"\n {said}\n", p.stdout)
            p = subprocess.run([sys.executable, "-m", "determino", "--line", *more, *given], input="observe\n",
                               capture_output=True, text=True, encoding="utf-8", env=environment())
            self.assertIn(said, p.stdout)
        frames = printed("n 2", 100, 30, True, mainClass="shop.Till", classPath=str(DEBUGGED / "files"), sourcePaths=[str(DEBUGGED)])
        self.assertEqual(re.findall(r"^--- .*$", frames, re.M), ["--- start", "--- n", "--- 2"])
        self.assertEqual(len(frames.splitlines()), 3 * 31)
        self.assertRegex(frames.split("--- ")[2], r"▶  30 ")

    def test_the_screen_attaches_to_a_debugger_in_another_process(self):
        given = ["-cp", str(DEBUGGED / "files"), "--source", str(DEBUGGED), "shop.Till"]
        attach = [sys.executable, "-m", "determino", "--print", "--size", "100x30", "--attach"]
        with subprocess.Popen([sys.executable, "-m", "determino", "--serve", "0", *given], stdout=subprocess.PIPE, text=True,
                              encoding="utf-8", env=environment()) as served:
            self.addCleanup(served.kill)
            port = int(re.fullmatch(r"Listening at (\d+)\n", served.stdout.readline())[1])
            client = Client(("127.0.0.1", port))
            self.addCleanup(client.close)
            self.it = Screen(client, True)
            self.assertRegex(self.after(), r"▶  29 +opened\+\+;")
            self.assertRegex(self.after("n"), r"▶  30 ")
            self.assertRegex(self.after("F"), r" FAULTS .*\n PROCESS ")
            self.assertRegex(self.after("2"), r">▶ +0/0/0 +main +RUNNABLE")
            client.close()
            # The next screen finds the program where the first left it, and goes on from there.
            p = subprocess.run([*attach, f"localhost:{port}", "--keys", "n"], capture_output=True, text=True, encoding="utf-8",
                               env=environment())
            self.assertEqual((p.returncode, p.stderr), (0, ""))
            self.assertRegex(p.stdout, r"▶  31 ")
            again = Client(("127.0.0.1", port))
            self.addCleanup(again.close)
            self.it = Screen(again, True)
            self.assertRegex(self.after(), r"▶  31 ")
            self.assertIn(" Attached  |  main at shop.Till.main:31", self.after())
            # Who leaves so ends the program, and the debugger with it.
            again.close(ends=True)
            self.assertEqual(served.wait(30), 0)
        p = subprocess.run([*attach, str(port)], capture_output=True, text=True, encoding="utf-8", env=environment())
        self.assertEqual((p.returncode, p.stdout), (2, ""))
        p = subprocess.run([*attach, "nowhere"], capture_output=True, text=True, encoding="utf-8", env=environment())
        self.assertEqual((p.returncode, p.stdout), (2, ""))
        self.assertIn("--attach takes a port", p.stderr)

    def test_a_saved_world_is_opened(self):
        w = determino.World()
        w.history = True
        m = w.java(str(DEBUGGED / "files"), "shop.Till")
        m.threads[0].until("shop.Till.pay")
        with tempfile.TemporaryDirectory() as directory:
            path = os.path.join(directory, "saved")
            w.save(path)
            p = subprocess.run([sys.executable, "-m", "determino", "--print", "--source", str(DEBUGGED), "--load", path],
                               capture_output=True, text=True, encoding="utf-8", env=environment())
        self.assertEqual((p.returncode, p.stderr), (0, ""))
        self.assertRegex(p.stdout, r"▶  14 ")
        self.assertIn("At saved state", p.stdout)

    @unittest.skipIf(sys.platform == "win32", "Windows has no such terminals")
    def test_on_a_terminal(self):
        import pty
        terminal, its = pty.openpty()
        program = subprocess.Popen([sys.executable, "-m", "determino", "--screen", "--source", str(DEBUGGED),
                                    str(DEBUGGED / "files"), "shop.Till"], stdin=its, stdout=its, stderr=its,
                                   env=environment(TERM="xterm", COLUMNS="120", LINES="40"))
        os.close(its)
        said, until = b"", time.monotonic() + 60
        while b"opened++" not in said and time.monotonic() < until:
            if select.select([terminal], [], [], 1)[0]:
                said += os.read(terminal, 65536)
        self.assertIn(b"opened++", said)
        os.write(terminal, b"q")
        try:
            while os.read(terminal, 65536):
                pass
        except OSError:  # So Linux says that nobody is there any more.
            pass
        os.close(terminal)
        self.assertEqual(program.wait(), 0)


if __name__ == "__main__":
    unittest.main()

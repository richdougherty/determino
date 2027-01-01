"""The debugger, by its commands and what it says."""
import pathlib
import re
import shlex
import socket
import struct
import subprocess
import sys
import tempfile
import unittest
from concurrent.futures import ThreadPoolExecutor
from unittest import mock

from support import CLASSES, GUESTS, environment

import determino
from determino import _export
from determino.debugger import COMMANDS, HELP, QUIT, Debugger, full_name, main, words_of


class Exports(unittest.TestCase):
    """Sessions written as tests, which come to the same world again."""

    def session(self, main, *commands, kind=".py", **options):
        w, said = determino.World(), []
        w.java(CLASSES, main, **options)
        d = Debugger(w, None, said.append, _export.Made(CLASSES, main, options))
        for c in commands:
            d.command(c)
        with tempfile.TemporaryDirectory() as at:
            path = pathlib.Path(at, f"SessionTest{kind}")
            d.command(f"test {shlex.quote(str(path))}")
            self.assertIn("wrote", said[-1])
            return d, path.read_text(encoding="utf-8")

    def again(self, *session, **options):
        d, text = self.session(*session, **options)
        names = {}
        exec(compile(text.replace("def test_SessionTest():\n", "def test_SessionTest():\n    global world\n"), "a test", "exec"), names)
        names["test_SessionTest"]()
        self.assertTrue(names["world"].state_equals(d.world), text)
        return text.split("def test_SessionTest():\n")[1].replace(_export.quoted(CLASSES), chr(34) + "classes" + chr(34))

    def test_threads_that_are_steered_and_a_value_that_is_asked_for(self):
        self.assertEqual("""\
    world = determino.World()
    jvm = world.java("classes", "Buffers", memory="x86")
    thread_0 = jvm.begin("Thread-0")
    thread_0.until("load Buffers.y")
    thread_0.step()
    thread_1 = jvm.thread("Thread-1")
    thread_1.until("load Buffers.x")
    thread_1.step()
    assert jvm.static_field("Buffers.x") == 0
""", self.again("Buffers", "begin Thread-0", "until load Buffers.y", "stepi", "hold", "begin Thread-1", "until load Buffers.x",
                "stepi", "free Thread-0", "print Buffers.x", memory="x86"))

    def test_a_call_is_run_to_its_end(self):
        self.assertIn(".step_out()\n", self.again("Buffers", "until Buffers.main:15", "into", "out"))

    def test_what_went_back_is_said_as_far_as_it_was_done(self):
        text = self.again("Hasty", "go", "rgo Hasty.main", "line", "line all", "until ServerSocket.accept", "back", "go")
        self.assertIn("world.run(max_steps=", text)
        self.assertIn("# now main is at Hasty.main:", text)
        self.assertIn("main = jvm.main\n    main.next_line()\n    main.next_line(all=True)\n    world.run()\n", text)
        self.assertTrue(text.endswith("assert jvm.status == 0\n"), text)
        self.assertNotIn("until(", text)

    def test_a_thread_is_held_before_it_begins(self):
        """The session went back over its beginning."""
        text = self.again("Buffers", "begin Thread-0", "hold", "rgo Buffers.main", "go store Buffers.y", "stepi", memory="x86")
        self.assertIn("    thread_0 = determino.Thread(world, (0, 0, 1))\n"
                      '    thread_1 = world.run(until="store Buffers.y", hold=[thread_0]).thread\n    thread_1.step()\n', text)

    def test_threads_are_held_by_a_pattern_also_those_that_begin_later(self):
        text = self.again("Buffers", "hold Thread-*", "go", "threads", memory="x86")
        self.assertIn('    world.run(hold=["Thread-*"])\n', text)
        _, text = self.session("Buffers", "hold Thread-*", "go", kind=".java", memory="x86")
        self.assertIn('world.run().hold("Thread-*").go();', text)
        said = []
        w = determino.World()
        jvm = w.java(CLASSES, "Buffers")
        d = Debugger(w, None, said.append)
        d.command("hold Thread-*")
        d.command("go")
        self.assertEqual([t.name for t in jvm.threads if t.is_at("begins")], ["Thread-0", "Thread-1"], said)
        d.command("free Thread-*")
        d.command("go")
        self.assertEqual(jvm.status, 0, said)

    def test_what_comes_from_outside(self):
        text = self.again("Hasty", "break Hasty.main", "go", "tick 1.5", "clock -3", "disk-space 7", "disk-space all", "open-files 9", "open-files default", "native-memory report reuse",
                          "disk-latency 0.25", "type a \"b\" \\ é",
                          "settle", "set Hasty.plain = 3", "chaos 5", "hold disk", "delete 0", "go")
        for line in ('world.run(until="Hasty.main")',
                     "jvm.advance_time(1.5)", "jvm.shift_clock(-3.0)", "jvm.limit_disk_space(7)", "jvm.limit_disk_space(None)", "jvm.limit_open_files(9)",
                     "jvm.limit_open_files(None)", "jvm.set_disk_latency(0.25)", "jvm.flush_stores()",
                     'jvm.check_native_memory(on_error="report", reuse_addresses=True)',
                     'jvm.change("Hasty.plain", 3)', 'world.run(hold=["disk"], chaos=5)'):
            self.assertIn(f"    {line}\n", text)
        text = self.again("Hasty", "policy quantum=9 network=delayed", "go")
        self.assertIn('    world.run(policy="quantum=9 network=delayed")\n', text)
        _, text = self.session("Hasty", "policy quantum=9 network=delayed", "go", kind=".java")
        self.assertIn('world.run().policy(Policy.parse("quantum=9 network=delayed")).go();', text)

    def test_a_file_is_never_written_over_and_a_saved_session_is_loaded(self):
        with tempfile.TemporaryDirectory() as at:
            w, said = determino.World(), []
            w.java(CLASSES, "Hasty")
            saved, path = str(pathlib.Path(at, "saved")), pathlib.Path(at, "test_it.py")
            d = Debugger(w, None, said.append)
            for c in ("go Hasty.main", f"test {shlex.quote(str(path))}", f"save {shlex.quote(saved)}", f"load {shlex.quote(saved)}",
                      "go", f"test {shlex.quote(str(path))}", f"test {shlex.quote(str(path))}"):
                d.command(c)
            self.assertIn("initial state of session is unknown", "\n".join(said))
            self.assertIn("exists", said[-1])
            names = {}
            exec(path.read_text(encoding="utf-8"), names)
            names["test_it"]()

    def test_in_java(self):
        _, text = self.session("Buffers", "begin Thread-0", "until load Buffers.y", "line", "stepi 2", "hold", "begin Thread-1", "stepi",
                               "tick 1", "go", "print Buffers.x", kind=".java", memory="x86", arguments=["a"], seed=3)
        text = re.sub(r"(main.0.), \d+", r"\1, N", text)
        # A second has other numbers of ticks on macOS and Windows.
        text = re.sub(r"tick 0/\d+", "tick 0/T", text)
        self.assertIn(f"""\
class SessionTest {{
    @Test
    void theSameRunAgain() {{
        try (World world = new World()) {{
            Machine jvm = world.java({_export.quoted(CLASSES)}, "Buffers").memory("x86").arguments("a").seed(3L).start();
            EmulatedThread thread0 = jvm.begin("Thread-0");
            thread0.until(Point.load("Buffers.y"));
            thread0.until(Point.instruction("Buffers.lambda$main$0", N));
            for (int i = 0; i < 2; i++) thread0.step();
            EmulatedThread thread1 = jvm.thread("Thread-1");
            thread1.step();
            world.step("tick 0/T");
            world.run().hold(thread0).go();
            assertEquals(1L, jvm.staticField("Buffers.x"));
        }}
    }}
}}
""", text)


class Talks(unittest.TestCase):
    def setUp(self):
        self.said = []
        w = determino.World()
        w.java(CLASSES, "Buffers", memory="x86")
        self.debugger = Debugger(w, str(GUESTS), self.said.append)

    def say(self, *commands):
        self.said.clear()
        for c in commands:
            self.assertTrue(self.debugger.command(c))
        return "\n".join(self.said)

    def test_both_read_zero_when_their_stores_wait(self):
        self.say("begin Thread-0", "until load Buffers.y", "hold")
        self.assertIn(">    9             ra = y;", self.say("list"))
        self.say("stepi", "begin Thread-1")
        self.say("until load Buffers.x", "stepi", "free Thread-0")
        self.assertIn("console 0| 0,0", self.say("go"))

    def test_a_run_under_chaos_until_it_is_off(self):
        ends = set()
        for seed in range(8):
            w = determino.World()
            jvm = w.java(CLASSES, "Hasty")
            self.debugger = Debugger(w, None, self.said.append)
            self.say(f"chaos {seed}", "go")
            ends.add(jvm.console)
            self.say("back")
            self.assertEqual(str(self.debugger.world.policy), f"chaos={seed}")
            self.say("chaos off")
            self.assertEqual(str(self.debugger.world.policy), "")
        self.assertGreater(len(ends), 1)
        self.assertIn("specify chaos seed", self.say("chaos"))

    def test_the_policy_of_a_session(self):
        w = determino.World()
        jvm = w.java(CLASSES, "Turns")
        self.debugger = Debugger(w, None, self.said.append)
        self.assertIn("policy: default", self.say("policy"))
        self.assertIn("policy: quantum=50 priority=main:9 priority=c:1", self.say("policy quantum=50 priority=main:9 priority=c:1"))
        self.say("go")
        self.assertTrue(jvm.console.startswith("ccc"), jvm.console)
        self.assertIn("network is immediate, delayed or random", self.say("policy network=slow"))
        self.assertIn("policy: default", self.say("policy default"))

    def test_a_disk_and_the_time_stand_still_and_the_power_fails(self):
        w = determino.World()
        (m := w.java(CLASSES, "Buffers")).scripted_process("other")
        w.java(CLASSES, "Buffers")
        self.debugger = Debugger(w, None, self.said.append)
        self.assertIn("held: disk, time", self.say("hold disk time"))
        now = m.look("clock")
        self.assertIn("held: disk, time", self.say("go"))
        self.assertEqual(m.look("clock"), now)
        self.assertNotEqual((self.say("tick 1.5"), m.look("clock")), ("", now))
        self.say("free disk time", "cut 1")
        self.assertIn("no other machine 0", self.say("cut 0"))
        self.assertIn("no process 7", self.say("kill 7"))
        self.say("mend 1", "clock -3600", "power")
        # What was printed before stays to be read.
        self.assertIn("exited with 0", self.say("machine 0", "go"))
        self.assertEqual(len(self.debugger.machine.console.splitlines()), 2)

    def test_a_program_is_killed_and_that_is_gone_back_over(self):
        self.say("begin Thread-0", "kill")
        # As Linux and macOS have it, and Windows.
        self.assertIn(self.debugger.machine.processes[0].status, (137, 1))
        self.say("back")
        self.assertIsNone(self.debugger.machine.processes[0].status)
        self.assertIn("exited with 0", self.say("go"))

    def test_a_field_is_shown_as_each_thread_has_it(self):
        self.say("begin Thread-0", "until load Buffers.y", "hold", "begin Thread-1")
        self.assertEqual(self.say("views Buffers.x").splitlines(), [
            "Buffers.x",
            "  in memory  0",
            "  main       0",
            "  Thread-0   1  on its way: 1",
            "  Thread-1   0"])
        self.assertIn("Thread-0: 1 steps", self.say("drain 1"))
        self.assertIn("  Thread-1   1", self.say("views Buffers.x"))
        self.assertTrue(self.say("back", "views Buffers.x").endswith("  Thread-1   0"))
        self.assertTrue(self.say("settle", "views Buffers.x").endswith("  Thread-1   1"))
        self.assertIn("not a field or element", self.say("views Buffers.none"))

    def test_forward_again_through_what_was_gone_back_over(self):
        self.say("until Buffers.main:16", "go")
        end = self.debugger.world.copy()
        self.assertIn("16", self.say("reverse-continue Buffers.main:16"))
        self.assertIn("17", self.say("replay-next"))
        self.say("replay-stepi")
        self.assertIn("store Buffers.y", self.say("replay-continue store Buffers.y"))
        self.assertIn("no thread reaches that point before the end of recorded history", self.say("replay-continue Buffers.main:16"))
        self.assertTrue(self.debugger.world.state_equals(end))

    def test_it_goes_back_to_who_wrote_a_field_last(self):
        self.assertIn("exited with 0", self.say("go"))
        end = self.debugger.world.copy()
        said = self.say("rgo store Buffers.x")
        self.assertIn("Thread-0", said)
        self.assertIn(":8", said)
        self.assertEqual("0", self.say("print Buffers.x"))
        self.assertIn("no thread has reached that point", self.say("rc store Buffers.x"))
        with tempfile.TemporaryDirectory() as folder:
            file = str(pathlib.Path(folder) / "saved")
            # It looks at who is at work there, and not at the main thread, which waits.
            self.assertIn(said.splitlines()[0], self.say(f'save "{file}"', f'load "{file}"'))
        self.assertTrue(self.say("script").startswith("run "))
        self.assertIn("exited with 0", self.say("go"))
        self.assertEqual(self.debugger.machine.console, end.machines[0].console)

    def test_it_goes_back_by_lines_and_steps(self):
        self.say("until Buffers.main:16")
        self.assertIn("Buffers.main:15", self.say("rline"))
        self.assertIn("Buffers.main:7", self.say("rn 2"))
        self.assertIn("no earlier line", self.say("rn 9"))

    def test_it_goes_out_of_a_call_and_back_to_where_it_was_made(self):
        self.say("until Buffers.main:15", "into")
        inside = self.say("where").splitlines()
        self.assertGreater(len(inside), 1)
        # Nothing of line 15 is left to do.
        self.assertIn("Buffers.main:16", self.say("out"))
        self.assertIn("root frame", self.say("out"))
        self.say("rline", "into")
        self.assertEqual(self.say("where").splitlines(), inside)
        self.assertIn("Buffers.main:15", self.say("rout"))
        self.assertIn("its caller is not in history", self.say("rout"))

    def test_the_commands_of_going_back_by_lines(self):
        self.assertIn("Buffers.main:16", self.say("until Buffers.main:16"))
        self.assertIn("Thread.start", self.say("rsi", "where"))

    def test_reverse_step_goes_into_calls(self):
        self.assertIn("Buffers.main:16", self.say("until Buffers.main:16"))
        self.assertIn("Thread.start", self.say("reverse-step", "where"))
        self.assertIn("Buffers.main:15", self.say("reverse-finish"))

    def test_back_is_as_it_was(self):
        self.say("break Buffers:16")
        self.assertIn("main at Buffers.main:16", self.say("go"))
        there = self.debugger.world.copy()
        self.assertIn("exited with 0", self.say("go"))
        self.assertIn("Buffers.main:16", self.say("back"))
        self.assertTrue(self.debugger.world.state_equals(there))
        self.assertIn("console 0| 0,1", self.say("go"))
        self.assertIn("only 2 commands to undo", self.say("back 5"))

    def test_lines_go_over_calls_and_into_them(self):
        self.say("until Buffers.main:15")
        self.assertIn("Buffers.main:16", self.say("line"))
        self.assertIn("java.lang.Thread.start:", self.say("into"))
        self.assertIn(" b.start();", self.say("up"))

    def test_values_are_shown(self):
        self.say("until Buffers.main:16")
        self.assertIn("<java.lang.Thread@", self.say("locals"))
        self.assertIn("name = 'Thread-0'", self.say("print @%d" % self.local(1)))
        self.assertEqual("'Thread-0'", self.say("print #1.name"))
        self.assertEqual("0", self.say("print Buffers.x"))
        self.assertIn("no local variable or static field", self.say("print Buffers.none"))
        self.assertEqual("5", self.say("print Math.max(Buffers.x, 2) + 3"))
        self.assertIn("nothing", self.say("print nothing + 1"))

    def local(self, n):
        return self.debugger.scope.call.locals[n]

    def test_what_was_recorded_leads_to_the_same_world(self):
        self.say("begin Thread-0", "until load Buffers.y", "do 9/9", "nonsense", "hold", "go")
        with tempfile.TemporaryDirectory() as directory:
            self.say(f"record {directory}/commands")
            commands = pathlib.Path(directory, "commands").read_text(encoding="utf-8").splitlines()
        there = self.debugger.world
        self.assertEqual(len(commands), 4)
        self.setUp()
        self.say(*commands)
        self.assertTrue(self.debugger.world.state_equals(there))

    def test_a_path_keeps_its_backslashes(self):
        for path in [r"C:\new\files", r"C:\my files\one", "it's", "a#b"]:
            self.assertEqual(words_of(f"record {shlex.quote(path)}"), ["record", path])
        self.assertEqual(words_of(r"record C:\new\files"), ["record", r"C:\new\files"])

    def test_letters_that_the_console_does_not_have_are_shown_by_number(self):
        """As on Windows, where they often are few."""
        p = subprocess.run([sys.executable, "-m", "determino", CLASSES, "Streams"], input="go\n",
                           capture_output=True, text=True, env=environment(PYTHONIOENCODING="ascii"))
        self.assertEqual((p.returncode, p.stderr), (0, ""))
        self.assertIn(r"[\xe9]", p.stdout)

    def test_the_line_debugger_begins_at_the_first_line_of_main(self):
        """Not at the JVM's first step, from where `line` would run past the program's lines."""
        files = str(GUESTS / "debugged" / "files")
        p = subprocess.run([sys.executable, "-m", "determino", "--line", "-cp", files, "shop.Till"], input="line\nback\n",
                           capture_output=True, text=True, encoding="utf-8", env=environment())
        self.assertEqual((p.returncode, p.stderr), (0, ""))
        at = [line.split(":")[1] for line in p.stdout.splitlines() if line.startswith("main at shop.Till.main:")]
        self.assertEqual(at, ["29", "30", "29"])

    def test_a_field_is_set_by_the_address_of_its_object(self):
        w = determino.World()
        w.java(str(GUESTS / "debugged" / "files"), "shop.Till")
        self.debugger = Debugger(w, None, self.said.append)
        thread = next(iter(w.machines)).begin("other").until("shop.Till.pay")
        self.say("thread " + "/".join(map(str, thread.who)))
        at = re.search(r"@(\d+)", self.say("print this"))[1]
        self.say(f"set @{at}.names = null")
        self.assertEqual("None", self.say(f"print @{at}.names"))
        self.assertIn("has no field name", self.say(f"print @{at}.name"))
        self.assertIn("out of bounds for array of length 3", self.say(f"print @{at}.coins[3]"))

    def test_fields_are_those_of_the_threads_own_process(self):
        w = determino.World()
        m = w.java(CLASSES, "Buffers", start=False)
        other = m.java("Buffers")
        thread = other.begin("Thread-0").until("load Buffers.y")
        self.debugger = Debugger(w, None, self.said.append)
        self.say("thread " + "/".join(map(str, thread.who)))
        self.assertEqual("1", self.say("print Buffers.x"))

    def test_a_quirk_is_switched_by_an_option(self):
        with mock.patch.object(determino.World, "java", side_effect=ValueError("enough")) as java, \
                mock.patch("sys.stderr"):
            main(["--quirk", "c1-keeps-own-stores:off", "--quirk", "macos-sync", "classes", "Main"])
        self.assertEqual(java.call_args.kwargs["quirks"], {"c1-keeps-own-stores": False, "macos-sync": True})

    def embrace(self):
        w = determino.World()
        w.java(CLASSES, "Embrace")
        self.debugger = Debugger(w, None, self.said.append)

    def test_a_run_that_rests_says_why(self):
        self.embrace()
        self.assertEqual(self.say("why"), "a thread can continue")
        said = self.say("go").splitlines()
        self.assertRegex(said[0], r"after \d+ steps, no more steps possible")
        self.assertEqual(said[1], 'deadlock: 0/0/1 "left-first", 0/0/2 "right-first" are waiting for each other')
        self.assertRegex(said[2], r'  0/0/1 "left-first" BLOCKED on java.lang.Object@\d+, held by 0/0/2 "right-first"')
        self.assertEqual(self.say("why").splitlines(), said[1:])
        # A thread that cannot reach another line says the same.
        self.assertIn("did not reach another line: deadlock: 0/0/1", self.say("thread left-first", "line"))
        # Of a program that is over, the end is said, and nothing else.
        self.setUp()
        self.assertRegex(self.say("go"), r"no more steps possible\nmachine 0: the program exited with 0\nconsole 0")
        self.assertEqual(self.say("why"), "done: no threads remaining")

    def test_a_name_that_is_not_there_is_refused_with_those_near_it(self):
        self.assertEqual(self.say("brek Buffers.main"), "unknown command 'brek'; near matches: break; try help")
        for wrong, why in {"break Buffers.mian": "Buffers has no method mian; near matches: main",
                           "break store Buffers.z": "Buffers has no field z; there are: ra, rb, x, y",
                           "break Bufers.main": "class Bufers is not loaded or on the class path; near matches: Buffers",
                           "break Bufers:16": "class Bufers is not loaded or on the class path; near matches: Buffers",
                           "until new Bufers": "class Bufers is not loaded",
                           "go lock Bufers": "class Bufers is not loaded",
                           "rgo store Buffers.z": "Buffers has no field z",
                           "watch Buffers.main": "Buffers has no field main; it is a method",
                           "break Buffers.x": "Buffers has no method x; it is a field: `watch Buffers.x` stops before each write of it",
                           "catch Bufers": "class Bufers is not loaded"}.items():
            self.assertIn(why, self.say(wrong), wrong)
        self.assertEqual(self.say("break"), "no breakpoints")
        # A class that comes later, of the program or of the JDK, is known all the same; and one of the JDK is said to be unchecked.
        self.assertEqual(self.say("break java.util.concurrent.Phaser.register"),
                         "java.util.concurrent.Phaser is not loaded yet: its fields and methods are not checked\n0 java.util.concurrent.Phaser.register")
        self.assertEqual(self.say("break Buffers.lambda$main$0", "break Buffers:16", "break new int[]", "break lock Buffers").splitlines()[-3:],
                         ["1 Buffers.lambda$main$0", "2 Buffers:16", "3 new int[]", "4 lock Buffers"][-3:])

    def test_a_field_is_watched(self):
        self.assertEqual(self.say("watch Buffers.x"), "0 store Buffers.x\n1 swap Buffers.x")
        self.assertRegex(self.say("go"), r"Thread-0 at Buffers.lambda\$main\$0:8: store Buffers.x = 1")
        self.assertIn("no more steps possible", self.say("go"))

    def test_a_field_is_watched_for_another_value(self):
        # The first thread reads 0 and stores it over 0; the other reads 1.
        self.assertEqual(self.say("watch changes Buffers.ra", "watch changes Buffers.rb"),
                         "0 changes Buffers.ra\n0 changes Buffers.ra\n1 changes Buffers.rb")
        self.assertRegex(self.say("go"), r"Thread-1 at Buffers.lambda\$main\$1:13: store Buffers.rb = 1")
        self.assertIn("no more steps possible", self.say("go"))
        self.assertIn("Buffers has no field rx", self.say("watch changes Buffers.rx"))
        self.assertIn("specify field to watch", self.say("watch changes"))

    def test_an_exception_is_caught_by_its_class(self):
        w = determino.World()
        w.java(str(GUESTS / "debugged" / "files"), "shop.Till")
        self.debugger = Debugger(w, None, self.said.append)
        # It is not loaded yet, which is said.
        self.assertEqual(self.say("catch IllegalStateException"),
                         "java.lang.IllegalStateException is not loaded yet: its fields and methods are not checked\ncatch IllegalStateException")
        said = self.say("go")
        # The one of another class that comes first is gone past.
        self.assertIn("main at shop.Till.main:40", said)
        self.assertIn("about to throw java.lang.IllegalStateException", said)
        self.assertEqual(self.say("catch off", "catch"), "no breakpoints\ncatch any exception")
        self.assertIn("about to throw java.lang.IllegalArgumentException", self.say("back", "go"))

    def test_an_exception_is_caught_by_a_class_above_its_own(self):
        w = determino.World()
        w.java(str(GUESTS / "debugged" / "files"), "shop.Till")
        self.debugger = Debugger(w, None, self.said.append)
        self.assertIn("about to throw java.lang.IllegalArgumentException", self.say("catch RuntimeException", "go"))

    def test_go_stops_when_a_thread_blocks(self):
        w = determino.World()
        w.java(CLASSES, "Embrace")
        self.debugger = Debugger(w, None, self.said.append)
        self.assertEqual(self.say("break blocks Object"), "0 blocked on Object")
        self.assertRegex(self.say("go"), r"-first at the JVM.s wait for a monitor: lock java.lang.Object")
        self.assertIn("no more steps possible", self.say("delete 0", "go"))
        self.assertIn("class Bufers is not loaded", self.say("break blocked on Bufers"))
        words = "blocked on Object blocked load Till.balance blocks store Till.balance blocks"
        self.assertEqual(Debugger.points_in(words.split()),
                         ["blocked on Object", "blocked", "load Till.balance", "blocks", "store Till.balance", "blocks"])

    def test_kept_moments_are_listed_with_their_steps(self):
        self.assertIn("no snapshots", self.say("keep"))
        self.say("keep start", "until Buffers.main:16", "keep later")
        self.assertRegex(self.say("keep"), r"start: after 0 steps\nlater: after \d+ steps")
        self.assertIn("no snapshot named latr; near matches: later", self.say("restore latr"))

    def test_bookmarks_are_saved_with_the_history(self):
        self.till()
        self.assertIn("no bookmarks", self.say("bookmark"))
        self.say("until-thread other", "until Till.pay:14", "bookmark before the first payment", "next", "bookmark after")
        self.assertRegex(self.say("bookmark"), r"^before: step \d+, (\w+): the first payment\nafter: step \d+, \1$")
        self.assertRegex(self.say("goto-bookmark before"), r"^the first payment\n\w+ at shop\.Till\.pay:14")
        with tempfile.TemporaryDirectory() as at:
            # The second one is ahead.
            loaded = self.say(f"save {shlex.quote(at + '/s')}", f"load {shlex.quote(at + '/s')}")
        self.assertRegex(loaded, r"before: step \d+, \w+: the first payment\nafter: step \d+")
        self.assertRegex(self.say("goto-bookmark after"), r" at shop\.Till\.pay:15")
        self.assertIn("no bookmark named aftr; near matches: after", self.say("goto-bookmark aftr"))
        # A session whose program has ended can be loaded too.
        with tempfile.TemporaryDirectory() as at:
            self.assertIn("no longer exists", self.say("continue", f"save {shlex.quote(at + '/s')}", f"load {shlex.quote(at + '/s')}"))
        # What is ahead goes when something else is done.
        self.say("goto-bookmark before", "tick 1")
        self.assertRegex(self.say("bookmark"), r"^before: [^\n]*$")
        self.say("undo", "delete-bookmark before")
        self.assertNotIn("before", self.say("bookmark"))
        self.assertIn("no bookmark named before", self.say("delete-bookmark before"))

    def till(self, **more):
        w = determino.World()
        w.java(str(GUESTS / "debugged" / "files"), "shop.Till")
        self.debugger = Debugger(w, None, self.said.append, **more)

    def test_changes_says_what_the_last_command_changed_and_who_stored_it(self):
        self.till()
        self.assertEqual(self.say("changes"), "no command has changed anything yet")
        self.say("until shop.Till:36", "keep before")
        said = self.say("line", "changes")
        stored = r' = 103 \(was 3\)  by 0/0/0 "main" at shop\.Till\.pay:15, step \d+\n'
        self.assertRegex(said, r"MEMORY\n  shop\.Till@\d+\.balance" + stored)
        # What the JDK's own classes stored is counted, and listed when all is asked for.
        self.assertNotIn("java.lang.Object[]", said)
        self.assertIn("\n  and 3 in the JDK's own classes: `changes all` lists them, or J on the screen\n", said)
        self.assertRegex(self.say("changes all"), r'  java\.lang\.Object\[\]@\d+\[3\] = "main" \(was null\)  by ')
        self.assertTrue(said.endswith("THREADS\n  0/0/0 main: shop.Till.main:36 -> shop.Till.main:37"), said)
        # A command that changes nothing in the world leaves what the last one changed.
        self.assertEqual(self.say("print shop.Till.opened", "changes"), "1\n" + said[said.index("MEMORY"):])
        # All that differs from a kept moment: here the other thread's payment, too.
        said = self.say("go shop.Till:39", "changes before")
        self.assertRegex(said, r"balance = 113 \(was 3\)")
        self.assertRegex(said, r"THREADS\n  0/0/0 main: shop\.Till\.main:36 -> shop\.Till\.main:39\n  0/0/1 other: ended")
        self.assertRegex(self.say("go shop.Till:40", "changes"), r"CONSOLE\n  0\| 113$")
        self.assertIn("no snapshot named befor; near matches: before", self.say("changes befor"))

    def test_what_is_the_jdks_own_in_a_list_of_changes(self):
        from determino.debugger import is_the_jdks
        main, jdk = '0/0/0 "main" at shop.Till.pay:15, step 9', '0/0/0 "main" at java.util.ArrayList.grow:237, step 9'
        for name, by, made, expected in (("shop.Till@449696.balance", jdk, False, False), ("java.util.ArrayList@449952.size", main, False, True),
                                         ("int[]@449976[0]", main, False, False), ("java.lang.Object[]@450000[3]", jdk, False, True),
                                         ("int[]@449976[0]", None, False, False), ("java.lang.Object[]@450000[3]", None, False, True),
                                         ("shop.Till@449696", main, True, False), ("java.util.ArrayList@449952", main, True, False),
                                         ("java.lang.Object[]@450000", jdk, True, True), ("java.util.List.class", main, True, True),
                                         ("memory@4096", main, False, True)):
            self.assertEqual(is_the_jdks(name, by, made), expected, (name, by))

    def test_a_refused_command_leaves_nothing_to_go_back_over(self):
        self.assertEqual(self.say("back"), "already at the start of the session")
        self.say("line")
        self.assertIn("no link is cut", self.say("heal"))
        self.assertIn("nowhere what?", self.say("until nowhere"))
        self.assertEqual(len(self.debugger.undo), 1)
        self.say("back")
        self.assertEqual(self.say("back"), "already at the start of the session")

    def test_changes_after_going_back_are_those_of_the_way_back(self):
        self.till()
        self.say("until shop.Till:36", "line")
        said = self.say("rline", "changes")
        self.assertRegex(said, r'balance = 3 \(was 103\)  by 0/0/0 "main" at shop\.Till\.pay:15, step \d+\n')
        self.assertRegex(self.say("changes all"), r"\[3\] = null \(was \"main\"\)\n")
        self.assertIn("0/0/0 main: shop.Till.main:37 -> shop.Till.main:36", said)
        # After `back` the world is as it was after the command before, and `changes` is about that one.
        self.assertRegex(self.say("back", "changes"), r"balance = 103 \(was 3\)")

    def test_who_stored_a_value_and_where_an_object_was_made(self):
        self.till()
        self.say("until shop.Till:36", "line")
        by = r'stored by 0/0/0 "main" at shop\.Till\.'
        self.assertRegex(self.say("who till.balance"), r"^till\.balance = 103: " + by + r"pay:15, step \d+$")
        self.assertRegex(self.say("who till.coins[1]"), r"^till\.coins\[1\] = 2: " + by + r"<init>:11, step \d+$")
        self.assertRegex(self.say("who shop.Till.opened"), r"^shop\.Till\.opened = 1: " + by + r"main:29, step \d+$")
        self.assertEqual(self.say("who till"), "till is a local variable and can only be modified by its own thread")
        self.assertEqual(self.say("who till.nothing"), "<shop.Till@%d> has no field or element nothing" % self.address("till"))
        self.assertRegex(self.say("born till"), r'^<shop\.Till@\d+>: made by 0/0/0 "main" at shop\.Till\.main:30, step \d+$')
        self.assertRegex(self.say("born till.names"), r"made by .* at shop\.Till\.<init>:9, step \d+$")
        self.assertRegex(self.say("born args"), r"^<java\.lang\.String\[\]@\d+>: made by 0/0/0 \"main\" at the JVM's call of main, step \d+$")
        self.assertIn("which has no address", self.say("born till.balance"))
        self.assertRegex(self.say("references till.names"), r"^shop\.Till@\d+\.names$")
        self.assertIn("no field and no element refers to <shop.Till@", self.say("refs till"))
        # The notes go back with the world: the payment before this one stored the balance then.
        before = self.say("who till.balance")
        self.assertRegex(self.say("rline", "who till.balance"), r"\ntill\.balance = 3: " + by + r"pay:15, step \d+$")
        self.assertEqual(self.say("back", "who till.balance"), "main at shop.Till.main:37: own Local(2)\n" + before)
        self.say("keep here", "go")
        self.assertEqual(self.say("restore here", "who till.balance").split("\n")[-1], before)

    def address(self, what):
        return determino.address(self.debugger.scope.read(what))

    def test_observing_is_switched_off_and_on(self):
        self.till()
        self.assertEqual(self.say("observe"), "tracing is on")
        self.say("until shop.Till:36")
        self.assertEqual(self.say("observe off", "who till.balance"),
                         "tracing is off\ntill.balance = 3: not recorded: `trace on` records from now on")
        self.assertNotIn("  by ", self.say("line", "changes"))
        # Going back doesn't switch it on again, and what is switched on knows what happens from then on.
        self.assertIn("not recorded", self.say("back", "who till.balance"))
        self.assertEqual(self.say("observe on", "who till.balance").split("\n")[1], "till.balance = 3: not written since tracing began")
        self.assertRegex(self.say("born till"), r"^<shop\.Till@\d+>: allocated before tracing began$")
        self.assertRegex(self.say("line", "who till.balance"), r"balance = 103: stored by 0/0/0")
        self.assertEqual(self.say("observe sometimes"), "specify `trace on` or `trace off`")
        self.till(observes=False)
        self.assertEqual(self.say("observe"), "tracing is off")

    def test_an_observed_session_takes_the_same_steps(self):
        worlds = []
        for observes in (True, False):
            self.till(observes=observes)
            self.say("until shop.Till:36", "line all", "go shop.Till:39")
            worlds.append(self.debugger.world)
        self.assertTrue(worlds[0].state_equals(worlds[1]))

    def test_the_world_is_not_observed_and_the_run_is_done_again_when_somebody_asks(self):
        self.till()
        self.say("until shop.Till:36", "line")
        self.assertFalse(self.debugger.world.observed)
        said = self.say("who till.balance")
        self.assertRegex(said, r"^till\.balance = 103: stored by 0/0/0 \"main\" at shop\.Till\.pay:15, step \d+$")
        self.assertFalse(self.debugger.world.observed)
        # A world that was observed all along says the same.
        at = self.debugger.scope.address("till.balance")
        w = self.debugger.world.copy()
        while w.undo():
            pass
        w.observe()
        while w.redo():
            pass
        self.assertTrue(w.observed and w.state_equals(self.debugger.world))
        self.assertTrue(said.endswith(w._native.origin(0, 0, at, False)[2]))

    def test_a_tag_is_shown_with_its_object(self):
        self.till()
        self.say("until shop.Till:36")
        at = self.address("till")
        self.assertEqual(self.say("tag"), "no tags: `tag WHAT NAME` gives an object a name")
        self.assertEqual(self.say("tag till first"), f"<shop.Till@{at} (first)>")
        self.assertEqual(self.say("tag"), f"first: shop.Till@{at}")
        self.assertEqual(self.say("print till").split("\n")[0], f"<shop.Till@{at} (first)>")
        self.assertIn(f"#1 till = {at}  or <shop.Till@{at} (first)>", self.say("locals"))
        self.assertIn(f"  shop.Till@{at} (first).balance = 103 (was 3)", self.say("line", "changes"))
        self.assertIn(f"<shop.Till@{at} (first)>: made by", self.say("born till"))
        # It stays when the session goes back, but not to before the object was made.
        self.assertEqual(self.say("back", "print till").split("\n")[-4], f"<shop.Till@{at} (first)>")
        self.assertEqual(self.say("rgo shop.Till.main", "tag").split("\n")[-1], f"first: shop.Till@{at} (not there now)")
        self.assertIn("specify object and tag name", self.say("tag till"))
        self.assertIn("specify tag name to remove; there are first", self.say("untag second"))
        self.assertEqual(self.say("untag first", "tag"), "no tags: `tag WHAT NAME` gives an object a name")

    def test_the_thread_that_left_main_is_listed_as_a_jvm_lists_it(self):
        w = determino.World()
        w.java(str(GUESTS / "debugged" / "files"), "Embrace")
        self.debugger = Debugger(w, None, self.said.append)
        self.assertIn("*0/0/0 main at ", self.say("threads"))
        self.assertIn("deadlock: ", self.say("go"))
        self.assertIn("0/0/0 DestroyJavaVM (waits) at the JVM's end: last", self.say("threads"))
        self.assertTrue(w.threads[0].ends_jvm and not w.threads[1].ends_jvm)
        self.assertEqual([(x.thread.who, x.state, x.on) for x in w.thread_states()][0], ((0, 0, 0), "RUNNABLE", None))

    def test_a_breakpoint_whose_line_first_links_a_class_is_left_at_once(self):
        w = determino.World()
        w.java(str(GUESTS / "debugged" / "files"), "shop.Till")
        self.debugger = Debugger(w, None, self.said.append)
        self.assertIn("main at shop.Till.main:30: own links new", self.say("break shop.Till:30", "break shop.Till:32", "go"))
        self.assertIn("main at shop.Till.main:32", self.say("go"))

    def test_the_accesses_to_a_field_are_listed(self):
        w = determino.World()
        w.java(str(GUESTS / "classes"), "Counter")
        self.debugger = Debugger(w, None, self.said.append)
        said = self.say("go", "access-log store Counter.without", "access-log Counter.without 2", "access-log Counter.none")
        self.assertRegex(said, r"Thread-1  store Counter@\d+\.without: 2  at Counter\.add:9")
        self.assertIn("the last 2 of 5:", said)
        self.assertIn("no accesses to Counter.none", said)

    def test_stale_loads_are_listed(self):
        w = determino.World()
        w.java(str(GUESTS / "classes"), "Counter")
        self.debugger = Debugger(w, None, self.said.append)
        self.assertIn("no stale loads", self.say("go", "stale-loads"))

    def test_a_timeline_is_drawn(self):
        w = determino.World()
        w.java(str(GUESTS / "classes"), "Counter")
        self.debugger = Debugger(w, None, self.said.append)
        said = self.say("go", "timeline 30").splitlines()
        [main] = [line for line in said if line.startswith("main ")]
        self.assertRegex(main, r"^main +[#+.BWT]{1,30}$")
        self.assertRegex(said[-1], "# running .* T timed waiting")
        lanes = w.timeline().threads
        self.assertEqual((lanes[0].thread.who, lanes[0].name), ((0, 0, 0), "main"))
        self.assertTrue({"RUNNING", "WAITING"} <= {s.state for s in lanes[0].spans})
        for lane in lanes:
            self.assertTrue(all(a.end == b.start and a.state != b.state for a, b in zip(lane.spans, lane.spans[1:])), lane)
        with self.assertRaisesRegex(ValueError, "no history recorded"):
            determino.World().timeline()

    def test_all_commands_are_told_of(self):
        for name in [n[3:].replace("_", "-") for n in dir(Debugger) if n.startswith("do_")]:
            self.assertIn(name, HELP + " help", name)
            self.assertIn(name, COMMANDS)
        for name in [*COMMANDS, *QUIT]:
            self.assertIn(name, HELP + " help")

    def test_earlier_names_of_commands_still_work(self):
        self.assertEqual(self.say("look console"), self.say("info console"))
        self.assertEqual([full_name(w) for w in ("go", "line", "rgo", "hold", "who", "s", "n", "c")],
                         ["continue", "next", "reverse-continue", "suspend", "last-write", "step", "next", "continue"])
        self.assertIn("resume N...", self.say("help resume"))
        self.assertIn("near matches: reverse-step", self.say("reverse-ste"))

    def test_next_and_step_take_a_count(self):
        self.say("next 2")
        there = self.say("where")
        self.say("undo", "next", "next")
        self.assertEqual(self.say("where"), there)
        self.assertIn("unexpected 'x'", self.say("next x"))

    def test_a_machine_without_a_program_has_no_end_to_tell_of(self):
        self.debugger.world.machine("nobody")
        self.assertRegex(self.say("go"), r"no more steps possible\nmachine 0: the program exited with 0\nconsole 0")

    def test_a_profile_goes_on_and_says_where_the_steps_went(self):
        said = self.say("profile")
        self.assertIn("steps, no more steps possible", said)
        self.assertRegex(said, r"[\d,]+ steps: .*% own")
        steps = re.search(r"after (\d+) steps", said)[1]
        self.say("back")
        self.assertIn(f"after {steps} steps", self.say("go"))

    def test_faults_are_listed_by_part_and_one_is_done_by_its_number_or_its_step(self):
        listed = self.say("faults")
        # A machine with Windows has no signal.
        self.assertRegex(listed, r"^PROCESS\n( +\d+ +signal 0/0/15 +\S.*\n)? +\d+ +kill 0/0 +\S.*\nMACHINE\n +\d+ +power 0 +power failure$")
        count = len(listed.splitlines()) - 2
        # The list alone changes nothing: there is already at the start of the session, and `record` doesn't write it.
        self.assertEqual((self.debugger.undo, self.debugger.recorded), ([], []))
        number = re.search(r"(\d+) +kill 0/0", listed)[1]
        self.assertEqual(self.say(f"faults {number}"), "did: kill 0/0 the process is killed (SIGKILL)")
        self.assertEqual(self.debugger.world.threads, [])
        self.assertNotIn("kill", self.say("faults"))
        self.say("back")
        self.assertEqual(len(self.debugger.world.threads), 1)
        self.assertIn("did: power 0 power failure", self.say("faults power 0"))
        self.assertEqual(self.debugger.world.script()[-1], "power 0")
        # What can't be done is refused, and why.
        self.assertEqual(self.say("faults 99"), f"unknown fault 99; `faults` lists {count} available")
        self.assertIn('no step is written "wander 1"', self.say("faults wander 1"))
        self.assertIn("cannot inject fault now: disk-space 0/2", self.say("faults disk-space 0/2"))
        self.assertIn("cannot inject fault now: lose 7", self.say("faults lose 7"))

    def machines(self, count):
        """A debugger for so many machines that send one another datagrams, and what it says to commands."""
        w, said = determino.World(), []
        for n in range(count):
            w.java(CLASSES, "Machines", arguments=["datagram"], name=f"m{n}")
        w.lossy = True
        d = Debugger(w, None, said.append)

        def say(*commands):
            said.clear()
            for c in commands:
                d.command(c)
            return "\n".join(said)
        return d, say

    def test_a_partition_cuts_the_links_between_groups_and_heal_mends_them(self):
        d, say = self.machines(3)
        self.assertEqual(say("partition 0,2 1"), "cut 4 links: 0/1, 1/0, 1/2, 2/1")
        self.assertIn("link 1 m1 to 0 m0: cut\n", d.machine.look("links"))
        self.assertIn("link 0 m0 to 2 m2: open\n", d.machine.look("links"))
        self.assertEqual(say("partition 0,2"), "no link to cut: these groups are already partitioned")
        self.assertEqual(say("partition 0 1 2"), "cut 2 links: 0/2, 2/0")
        self.assertEqual(say("heal"), "mended 6 links: 0/1, 0/2, 1/0, 1/2, 2/0, 2/1")
        self.assertEqual(say("heal"), "no link is cut")
        # The second `heal` was refused and left already at the start of the session: one `back` is before the first.
        say("back")
        self.assertEqual(d.machine.look("links").count(": cut\n"), 6)
        for wrong, why in (("partition", "specify partition groups"), ("partition 0,3", "unknown machine 3; valid machines are 0 to 2"),
                           ("partition 0,1 1", "machine 1 appears in multiple partitions"), ("partition a", "a is not a valid machine list")):
            self.assertIn(why, say(wrong))

    def test_a_link_with_latency_delivers_after_that_time(self):
        d, say = self.machines(2)
        self.assertEqual(say("latency 1 0.25"), "")
        self.assertIn("link 0 m0 to 1 m1: open, latency 250 ms\n", d.machine.look("links"))
        self.assertEqual("latency 0/1/250000000\nlatency 1/0/250000000", say("script"))
        self.assertIn("specify target machine and latency", say("latency 1"))
        self.assertIn("cannot be negative", say("latency 1 -1"))

    def test_a_packet_that_a_cut_link_holds_is_seen_and_lost(self):
        d, say = self.machines(2)
        # Without time, or machine 0 would wait for its second and then give up.
        say("partition 0 1", "hold time", "go")
        self.assertRegex(d.machine.look("links"), r'packet 1, machine 1 to 0: .* "\\u\{1\}", held by the cut link\n')
        self.assertIn("NETWORK\n", say("heal", "faults"))
        self.assertRegex(say("faults lose 1"), r"^did: lose 1 from \S+ to \S+ ")
        links = d.machine.look("links")
        self.assertEqual(("packet 1," in links, "packet 2," in links), (False, True))
        say("go")
        self.assertEqual(d.world.machines[0].console.splitlines()[0], "got 2 from m1")

    def test_a_bit_of_a_file_is_flipped_on_the_drive(self):
        first = self.debugger.machine.read_file("/app/Buffers.class")[0]
        self.assertEqual(self.say("rot /app/Buffers.class 0 7"), "flipped bit 7 of byte 0 of /app/Buffers.class")
        self.assertEqual(self.debugger.machine.read_file("/app/Buffers.class")[0], first ^ 0x80)
        self.assertEqual(self.debugger.world.script()[-1].split("/")[2:], ["0", "7"])
        self.say("back")
        self.assertEqual(self.debugger.machine.read_file("/app/Buffers.class")[0], first)
        self.assertIn("/app/Nothing.class is not a file on the disk of machine 0", self.say("rot /app/Nothing.class 0"))
        self.assertIn("cannot flip bit", self.say("rot /app/Buffers.class 0 8"))
        self.assertIn("cannot flip bit", self.say("rot /app/Buffers.class 99999999"))
        self.assertIn("specify file, byte offset", self.say("rot /app/Buffers.class"))

    def test_look_shows_a_component_or_some_lines_of_it(self):
        self.say("go")
        self.assertIn("-- memory: ", self.say("look"))
        self.assertEqual(self.say("look memory Buffers.x").splitlines(), ["Buffers.x = 1"])

    def test_a_debugger_comes_by_javas_own_protocol(self):
        w = determino.World()
        w.java(CLASSES, "Buffers")
        listener = determino.jdb.Listener(0)
        with ThreadPoolExecutor() as other, socket.create_connection(("127.0.0.1", listener.port)) as s:
            runs = other.submit(listener.runs, w._native, False)
            said = s.makefile("rwb")
            said.write(b"JDWP-Handshake")
            said.flush()
            self.assertEqual(said.read(14), b"JDWP-Handshake")

            def packet():
                size, number, flags, a, b = struct.unpack(">IIBBB", said.read(11))
                return number, flags, a, b, said.read(size - 11)
            # An event that all stand still for: the JVM has begun.
            self.assertEqual(packet()[1:4] + (90,), (0, 64, 100, 90))
            for number, (group, command) in enumerate([(1, 7), (1, 9)], 1):
                said.write(struct.pack(">IIBBB", 11, number, 0, group, command))
                said.flush()
                self.assertEqual(packet()[:4], (number, 0x80, 0, 0))
            self.assertEqual(runs.result(), 0)

    def test_the_program_ends_with_what_the_debugger_says(self):
        w = determino.World()
        w.java(CLASSES, "Buffers")
        listener = determino.jdb.Listener(0)
        with ThreadPoolExecutor() as other, socket.create_connection(("127.0.0.1", listener.port)) as s:
            runs = other.submit(listener.runs, w._native, False)
            s.sendall(b"JDWP-Handshake" + struct.pack(">IIBBBi", 15, 1, 0, 1, 10, 3))
            self.assertEqual(runs.result(), 3)

    def test_what_makes_no_sense_is_said_and_nothing_else_happens(self):
        w = determino.World()
        w.java(CLASSES, "Corners", arguments=["record"])
        self.debugger = Debugger(w, None, self.said.append)
        self.say("break Corners.main", "go")
        self.assertIn("3", self.say("print Corners.SOME.length"))
        for command in "machine -1", "thread 99999999999", "hold 0/0/999999999999":
            self.assertNotEqual(self.say(command), "", command)
        self.assertIn("Corners.main", self.say("where"))

    def test_a_breakpoint_with_a_condition_or_a_message(self):
        w = determino.World()
        w.java(str(GUESTS / "debugged" / "files"), "shop.Till")
        self.debugger = Debugger(w, None, self.said.append)
        self.assertEqual(self.say('break shop.Till.pay:14 if amount >= 2 && who.equals("main")'),
                         '0 shop.Till.pay:14 if amount >= 2 && who.equals("main")')
        self.assertIn("main at shop.Till.pay:14", self.say("go"))
        self.assertIn("2", self.say("print amount"))
        # Back: 0 and 1 came by before, and don't count either.
        self.say("bookmark here")
        self.assertIn("no thread has reached that point", self.say("reverse-continue"))
        self.assertIn("2", self.say("print amount"))
        # A message stops nothing, and the one without a value says so.
        said = self.say("delete 0", "break shop.Till.pay:17 log {who} paid {amount}, {nothing}", "go")
        self.assertIn('"main" paid 2, <', said)
        self.assertIn('"other" paid 10, <', said)
        self.assertIn("no more steps possible", said)
        self.assertIn("missing breakpoint", self.say("break if amount > 1"))

    def test_a_condition_that_has_no_value_stops(self):
        w = determino.World()
        w.java(str(GUESTS / "debugged" / "files"), "shop.Till")
        self.debugger = Debugger(w, None, self.said.append)
        said = self.say("break shop.Till.pay:14 if nothing > 1", "go")
        self.assertIn("the condition nothing > 1: ", said)
        self.assertIn("main at shop.Till.pay:14", said)

    def test_who_waits_at_a_breakpoint_is_told_of_once(self):
        w = determino.World()
        w.java(CLASSES, "Counter")
        self.debugger = Debugger(w, None, self.said.append)
        # Thread-1 has the lock, and Thread-0, which comes before it in each round, waits for it.
        self.say("begin Thread-0", "hold", "begin Thread-1", "until store Counter.with", "free Thread-0", "thread 0/0/1")
        self.say("until lock Counter", "break lock Counter")
        said = [self.say("go") for _ in range(3)]
        self.assertIn("no more steps possible", said[-1], said)
        self.assertEqual(w.machines[0].console.replace("\r\n", "\n"), "with 2, without 2\n")


if __name__ == "__main__":
    unittest.main()

"""The debugger, by its commands and what it says."""
import os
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

HERE = pathlib.Path(__file__).parent
sys.path.insert(0, str(HERE.parent))

import determino  # noqa: E402
from determino.debugger import HELP, WORDS, Debugger, main, words_of  # noqa: E402

GUESTS = HERE.parent.parent / "guests"


class Talks(unittest.TestCase):
    def setUp(self):
        self.said = []
        w = determino.World()
        w.java(str(GUESTS / "classes"), "Buffers", memory="x86")
        self.debugger = Debugger(w, str(GUESTS), self.said.append)

    def say(self, *commands):
        self.said.clear()
        for c in commands:
            self.assertTrue(self.debugger.command(c))
        return "\n".join(self.said)

    def test_both_read_zero_when_their_stores_wait(self):
        self.say("begin Thread-0", "until load Buffers.y", "hold")
        self.assertIn(">    9             ra = y;", self.say("list"))
        self.say("step", "begin Thread-1")
        self.say("until load Buffers.x", "step", "free Thread-0")
        self.assertIn("console 0| 0,0", self.say("go"))

    def test_a_disk_and_the_time_stand_still_and_the_power_fails(self):
        w = determino.World()
        (m := w.java(str(GUESTS / "classes"), "Buffers")).scripted_process("other")
        w.java(str(GUESTS / "classes"), "Buffers")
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
        self.assertIn("ended with 0", self.say("machine 0", "go"))
        self.assertEqual(len(self.debugger.machine.console.splitlines()), 2)

    def test_a_program_is_killed_and_that_is_gone_back_over(self):
        self.say("begin Thread-0", "kill")
        # As Linux and macOS have it, and Windows.
        self.assertIn(self.debugger.machine.processes[0].status, (137, 1))
        self.say("back")
        self.assertIsNone(self.debugger.machine.processes[0].status)
        self.assertIn("ended with 0", self.say("go"))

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

    def test_views_from_a_script(self):
        w = determino.World()
        jvm = w.java(str(GUESTS / "classes"), "Buffers", memory="arm")
        a = jvm.begin("Thread-0")
        b = jvm.begin("Thread-1", hold=[a])
        a.until("store Buffers.x").step()
        x = jvm.views("Buffers.x")
        self.assertEqual((x.in_memory, x[a].may_load, x["Thread-1"].may_load, x[b].on_its_way), (1, [1], [1, 0], []))
        arguments = jvm.main.calls[-1].local(0)
        self.assertRaises(ValueError, jvm.views, arguments, 0)

    def test_it_goes_back_to_who_wrote_a_field_last(self):
        self.assertIn("ended with 0", self.say("go"))
        end = self.debugger.world.copy()
        said = self.say("rgo store Buffers.x")
        self.assertIn("Thread-0", said)
        self.assertIn(":8", said)
        self.assertEqual("0", self.say("print Buffers.x"))
        self.assertIn("since the beginning", self.say("rc store Buffers.x"))
        with tempfile.TemporaryDirectory() as folder:
            file = str(pathlib.Path(folder) / "saved")
            # It looks at who is at work there, and not at the main thread, which waits.
            self.assertIn(said.splitlines()[0], self.say(f'save "{file}"', f'load "{file}"'))
        self.assertTrue(self.say("script").startswith("run "))
        self.assertIn("ended with 0", self.say("go"))
        self.assertEqual(self.debugger.machine.console, end.machines[0].console)

    def test_it_goes_back_by_lines_and_steps(self):
        self.say("until Buffers.main:16")
        self.assertIn("Buffers.main:15", self.say("rline"))
        self.assertIn("Buffers.main:7", self.say("rn 2"))
        self.assertIn("no earlier line", self.say("rn 9"))
        self.assertIn("Buffers.main:16", self.say("until Buffers.main:16"))
        self.assertIn("Thread.start", self.say("rs", "where"))

    def test_a_script_goes_back_and_on(self):
        w = determino.World()
        jvm = w.java(str(GUESTS / "classes"), "Buffers")
        self.assertRaises(ValueError, w.back_to, "store Buffers.x")
        w.history = True
        w.run()
        end = w.copy()
        writer = w.back_to("store Buffers.x")
        self.assertEqual((writer.name, jvm.static_field("Buffers.x")), ("Thread-0", 0))
        self.assertIsNone(w.back_to("store Buffers.x"))
        self.assertEqual(w.on_to("store Buffers.rb").name, "Thread-1")
        self.assertIsNone(w.on_to("store Buffers.rb"))
        self.assertTrue(w.same_as(end))
        self.assertTrue(w.undo() and not w.undo() and w.redo())
        self.assertTrue(w.same_as(end))

    def test_back_is_as_it_was(self):
        self.say("break Buffers:16")
        self.assertIn("main at Buffers.main:16", self.say("go"))
        there = self.debugger.world.copy()
        self.assertIn("ended with 0", self.say("go"))
        self.assertIn("Buffers.main:16", self.say("back"))
        self.assertTrue(self.debugger.world.same_as(there))
        self.assertIn("console 0| 0,1", self.say("go"))
        self.assertIn("only 2 available to go back over", self.say("back 5"))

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

    def local(self, n):
        return self.debugger.the_call().locals[n]

    def test_what_was_recorded_leads_to_the_same_world(self):
        self.say("begin Thread-0", "until load Buffers.y", "do 9/9", "nonsense", "hold", "go")
        with tempfile.TemporaryDirectory() as directory:
            self.say(f"record {directory}/commands")
            commands = pathlib.Path(directory, "commands").read_text(encoding="utf-8").splitlines()
        there = self.debugger.world
        self.assertEqual(len(commands), 4)
        self.setUp()
        self.say(*commands)
        self.assertTrue(self.debugger.world.same_as(there))

    def test_a_path_keeps_its_backslashes(self):
        for path in [r"C:\new\files", r"C:\my files\one", "it's", "a#b"]:
            self.assertEqual(words_of(f"record {shlex.quote(path)}"), ["record", path])
        self.assertEqual(words_of(r"record C:\new\files"), ["record", r"C:\new\files"])

    def test_letters_that_the_console_does_not_have_are_shown_by_number(self):
        """As on Windows, where they often are few."""
        p = subprocess.run([sys.executable, "-m", "determino", str(GUESTS / "classes"), "Streams"], input="go\n",
                           capture_output=True, text=True, cwd=HERE.parent, env={**os.environ, "PYTHONIOENCODING": "ascii"})
        self.assertEqual((p.returncode, p.stderr), (0, ""))
        self.assertIn(r"[\xe9]", p.stdout)

    def test_a_quirk_is_switched_by_an_option(self):
        with mock.patch.object(determino.World, "java", side_effect=ValueError("enough")) as java, \
                mock.patch("sys.stderr"):
            main(["--quirk", "c1-keeps-own-stores:off", "--quirk", "macos-sync", "classes", "Main"])
        self.assertEqual(java.call_args.kwargs["quirks"], {"c1-keeps-own-stores": False, "macos-sync": True})

    def test_all_commands_are_told_of(self):
        for name in [n[3:].strip("_") for n in dir(Debugger) if n.startswith("do_")]:
            self.assertIn(name, HELP + " help", name)
        for name in WORDS.values():
            self.assertIn(name, HELP + " help")

    def test_a_machine_without_a_program_has_no_end_to_tell_of(self):
        self.debugger.world.machine("nobody")
        self.assertRegex(self.say("go"), r"nothing more can happen\nmachine 0: the program ended with 0\nconsole 0")

    def test_a_profile_goes_on_and_says_where_the_steps_went(self):
        said = self.say("profile")
        self.assertIn("steps, nothing more can happen", said)
        self.assertRegex(said, r"[\d,]+ steps: .*% own")
        steps = re.search(r"after (\d+) steps", said)[1]
        self.say("back")
        self.assertIn(f"after {steps} steps", self.say("go"))

    def test_look_shows_a_component_or_some_lines_of_it(self):
        self.say("go")
        self.assertIn("-- memory: ", self.say("look"))
        self.assertEqual(self.say("look memory Buffers.x").splitlines(), ["Buffers.x = 1"])

    def test_a_debugger_comes_by_javas_own_protocol(self):
        w = determino.World()
        w.java(str(GUESTS / "classes"), "Buffers")
        listener = determino.jdb.Listener(0)
        with ThreadPoolExecutor() as other, socket.create_connection(("127.0.0.1", listener.port)) as s:
            runs = other.submit(listener.runs, w._w, False)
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


if __name__ == "__main__":
    unittest.main()

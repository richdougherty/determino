"""The debugger, by its commands and what it says."""
import os
import pathlib
import re
import shlex
import subprocess
import sys
import tempfile
import unittest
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

    def test_back_is_as_it_was(self):
        self.say("break Buffers:16")
        self.assertIn("main at Buffers.main:16", self.say("go"))
        there = self.debugger.world.copy()
        self.assertIn("ended with 0", self.say("go"))
        self.assertIn("Buffers.main:16", self.say("back"))
        self.assertTrue(self.debugger.world.same_as(there))
        self.assertIn("console 0| 0,1", self.say("go"))
        self.assertIn("there are 2 to go back over", self.say("back 5"))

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
        self.assertIn("no local and no static field", self.say("print Buffers.none"))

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

    def test_a_profile_goes_on_and_says_where_the_steps_went(self):
        said = self.say("profile")
        self.assertIn("steps nothing more can happen", said)
        self.assertRegex(said, r"[\d,]+ steps: .*% own")
        steps = re.search(r"after (\d+) steps", said)[1]
        self.say("back")
        self.assertIn(f"after {steps} steps", self.say("go"))

    def test_look_shows_a_component_or_some_lines_of_it(self):
        self.say("go")
        self.assertIn("-- memory: ", self.say("look"))
        self.assertEqual(self.say("look memory Buffers.x").splitlines(), ["Buffers.x = 1"])


if __name__ == "__main__":
    unittest.main()

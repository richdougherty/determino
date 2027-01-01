"""A world as a file describes it, for a script and for the debugger."""
import json
import os
import pathlib
import subprocess
import sys
import tempfile
import unittest

from support import CLASSES

import determino

PYTHON = str(pathlib.Path(determino.__file__).parent.parent)


class WorldFile(unittest.TestCase):
    def setUp(self):
        at = tempfile.TemporaryDirectory()
        self.addCleanup(at.cleanup)
        self.at = pathlib.Path(at.name)
        (self.at / "classes").symlink_to(pathlib.Path(CLASSES).resolve())

    def written(self, *machines, **top):
        path = self.at / "world.json"
        path.write_text(json.dumps({"format": 1, "machines": [{"class_path": ["classes"], **m} for m in machines], **top}))
        return str(path)

    def debugger(self, *args):
        environment = {**os.environ, "PYTHONPATH": PYTHON}
        return subprocess.run([sys.executable, "-m", "determino", *args], input="", capture_output=True, text=True, env=environment, cwd=self.at)

    def test_it_is_the_world_that_calls_make(self):
        world = determino.World.from_file(self.written({"main": "Turns", "memory": "arm", "processors": 2, "options": ["-Dx=1"]}))
        same = determino.World()
        same.java(CLASSES, "Turns", memory="arm", processors=2, options=["-Dx=1"])
        world.run()
        same.run()
        self.assertEqual(world.machines[0].console, "aaabbbccc")
        self.assertEqual(world.machines[0].status, 0)
        self.assertEqual(same.machines[0].console, "aaabbbccc")

    def test_a_policy_and_settings_that_override_the_files(self):
        path = self.written({"main": "Turns", "memory": "arm"}, policy="quantum=50 priority=main:9 priority=c:1", note="for a test")
        world = determino.World.from_file(path, memory="x86", seed=3)
        self.assertEqual(str(world.policy), "quantum=50 priority=main:9 priority=c:1")
        world.run()
        self.assertTrue(world.machines[0].console.startswith("ccc"))

    def test_files_on_the_disk_of_two_machines(self):
        (self.at / "in.txt").write_text("from outside")
        files = {"/data/a": {"text": "é\n"}, "/data/b": {"path": "in.txt"}}
        world = determino.World.from_file(self.written({"main": "Turns", "files": files}, {"main": "Turns", "name": "other"}))
        one, other = world.machines
        self.assertEqual((one.read_file("/data/a"), one.read_file("/data/b")), ("é\n".encode(), b"from outside"))
        self.assertEqual([m.console for m in world.machines], ["", ""])
        with self.assertRaisesRegex(ValueError, "memory are for a world of one machine|memory .* one machine"):
            determino.World.from_file(self.written({"main": "Turns"}, {"main": "Turns"}), memory="arm")

    def test_what_is_wrong_is_refused_with_its_place(self):
        for machine, said in [({"main": "Turns", "jdk": "3"}, "asks for JDK 3, and the one in .* is "),
                              ({"main": "Turns", "proccessors": 1}, r"world.json: unknown key machines\[0\].proccessors: did you mean processors\?"),
                              ({"main": "Turns", "class_path": ["nowhere"]}, "nowhere does not exist"),
                              ({"main": "Turns", "jdk": {"path": "nowhere"}}, "nowhere")]:
            with self.assertRaisesRegex((ValueError, OSError), said):
                determino.World.from_file(self.written(machine))
        with self.assertRaisesRegex((ValueError, OSError), "none.json"):
            determino.World.from_file("none.json")

    def test_the_debugger_starts_with_it(self):
        path = self.written({"main": "Turns", "memory": "arm"})
        (self.at / "commands").write_text("go\ntest again.py\n")
        ran = self.debugger("--world", path, "--memory", "x86", "--commands", "commands")
        self.assertIn(f"{path}: overridden by options: memory", ran.stdout, ran.stderr)
        self.assertIn("aaabbbccc", ran.stdout)
        text = (self.at / "again.py").read_text()
        self.assertIn(f'world = determino.World.from_file({json.dumps(str(path))}, memory="x86")\n    jvm = world.machines[0]\n', text)
        subprocess.run([sys.executable, "-c", "import again; again.test_again()"], check=True, cwd=self.at, env={**os.environ, "PYTHONPATH": PYTHON})
        ran = self.debugger("--world", path, "--print", "--size", "100x30")
        self.assertIn("Turns", ran.stdout, ran.stderr)
        self.assertEqual(self.debugger("--world", path, "-cp", "classes", "Turns").returncode, 2)


if __name__ == "__main__":
    unittest.main()

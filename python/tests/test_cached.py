"""Worlds that are kept on the disk: when one is read back, and when it is made anew."""
import os
import pathlib
import shutil
import sys
import tempfile
import time
import unittest
from unittest import mock

from support import CLASSES

import determino
from determino import _cached

made = []


def ready(classes, main="PutOff", steps=1000):
    made.append(main)
    w = determino.World()
    w.java(classes, main, memory="x86")
    w.run(max_steps=steps)
    return w


class Cached(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.where, self.classes = pathlib.Path(temporary.name, "kept"), pathlib.Path(temporary.name, "classes")
        self.classes.mkdir()
        for f in pathlib.Path(CLASSES).glob("PutOff*.class"):
            shutil.copy(f, self.classes)
        kept = mock.patch.dict(os.environ, {"DETERMINO_CACHE": str(self.where)})
        kept.start()
        self.addCleanup(kept.stop)
        made.clear()

    def is_made(self, *of):
        """Whether it was made for this, and not read."""
        before = len(made)
        world = determino.cached(ready, str(self.classes), *of)
        self.assertEqual(len(world.machines), 1)
        return len(made) > before

    def test_the_second_time_it_is_read_and_is_the_same_world(self):
        first = determino.cached(ready, str(self.classes))
        second = determino.cached(ready, str(self.classes))
        self.assertEqual(made, ["PutOff"])
        self.assertTrue(first.state_equals(second))
        self.assertTrue(second.state_equals(ready(str(self.classes))))
        first.run()
        second.run()
        self.assertTrue(first.state_equals(second))
        # Each is one's own.
        self.assertFalse(first.state_equals(determino.cached(ready, str(self.classes))))

    def test_it_is_made_anew_when_what_it_came_from_has_changed(self):
        self.assertTrue(self.is_made())
        self.assertFalse(self.is_made())
        self.assertTrue(self.is_made("PutOff", 1001))
        file = self.classes / "more.txt"
        file.write_text("one")
        self.assertTrue(self.is_made())
        file.write_text("two")
        self.assertTrue(self.is_made())
        file.write_text("one")
        self.assertFalse(self.is_made(), "that one is still there")
        with mock.patch.object(_cached, "_known_digest", "another determino"):
            self.assertTrue(self.is_made())
        self.assertFalse(self.is_made())

    def test_another_jdk_is_another_world(self):
        self.assertTrue(self.is_made())
        self.assertFalse(self.is_made())
        with mock.patch.object(_cached, "default_jdk", lambda: str(self.classes)):
            self.assertTrue(self.is_made())

    def test_a_function_that_says_something_else_is_another_one(self):
        def of(steps):
            text = f"def make(c):\n    made.append(1)\n    w = determino.World()\n    w.java(c, 'PutOff')\n    w.run(max_steps={steps})\n    return w\n"
            names = {"determino": determino, "made": made, "__name__": "somewhere"}
            exec(text, names)
            return names["make"]
        for steps, count in [(10, 1), (10, 1), (11, 2), (10, 2)]:
            determino.cached(of(steps), str(self.classes))
            self.assertEqual(len(made), count, steps)

    def test_a_file_that_cannot_be_read_is_made_anew(self):
        self.assertTrue(self.is_made())
        for f in self.where.iterdir():
            f.write_text("{")
        self.assertTrue(self.is_made())
        self.assertFalse(self.is_made())

    def test_a_file_that_changes_while_it_is_made_is_not_kept(self):
        def changes(classes):
            w = ready(classes)
            with open(os.path.join(classes, "late.txt"), "a") as f:
                f.write("more")
            return w
        for _ in range(2):
            determino.cached(changes, str(self.classes))
        self.assertEqual(len(made), 2)
        self.assertEqual(list(self.where.iterdir()), [])

    def test_the_oldest_go_when_there_are_too_many(self):
        self.is_made("PutOff", 10)
        one, = self.where.glob("*.world")
        os.utime(one, (time.time() - 100,) * 2)
        with mock.patch.object(_cached, "MAX_BYTES", one.stat().st_size + 1000):
            self.is_made("PutOff", 11)
        self.assertFalse(self.is_made("PutOff", 11))
        self.assertTrue(self.is_made("PutOff", 10))

    def test_off_keeps_nothing(self):
        with mock.patch.dict(os.environ, {"DETERMINO_CACHE": "off"}):
            self.assertTrue(self.is_made())
            self.assertTrue(self.is_made())
        self.assertFalse(self.where.exists())

    @unittest.skipIf(sys.platform == "win32", "Windows has other rights")
    def test_only_the_user_can_read_them(self):
        self.is_made()
        self.assertEqual(self.where.stat().st_mode & 0o077, 0)


if __name__ == "__main__":
    unittest.main()

"""Where a program's steps went."""
import os
import tempfile
import unittest

from support import world


class Profiles(unittest.TestCase):
    def test_a_profile_says_where_the_steps_went_and_changes_nothing(self):
        w, jvm = world("PutOff", memory="x86")
        other = w.copy()
        plain = other.run()
        with w.profile(every=1) as p:
            ended = w.run()
        self.assertTrue(w.state_equals(other))
        self.assertEqual((ended.reason, ended.steps), (plain.reason, plain.steps))
        # What isn't a thread's own step isn't in it: a store that reaches memory, say.
        self.assertLess(0.9 * ended.steps, p.steps)
        self.assertLessEqual(p.steps, ended.steps)
        self.assertIn("Thread-0", p.by("thread"))
        self.assertLess(0, p.by("total")["PutOff.goes"])
        self.assertLessEqual(p.by()["PutOff.goes"], p.by("total")["PutOff.goes"])
        self.assertEqual({"own", "load", "store"}, set(list(p.by("kind"))[:3]))
        with tempfile.TemporaryDirectory() as d:
            p.save(os.path.join(d, "putoff.txt"))
            with open(os.path.join(d, "putoff.txt")) as f:
                self.assertTrue(any(line.startswith("Thread-0;") and "PutOff.goes " in line for line in f))

    def test_the_profile_of_a_history_is_that_of_its_run(self):
        w, jvm = world("PutOff", memory="x86")
        with self.assertRaisesRegex(ValueError, "no history recorded"):
            w.history_profile()
        w.history = True
        with w.profile(every=1) as p:
            w.run()
        there = w.copy()
        self.assertEqual(w.history_profile(every=1).samples, p.samples)
        self.assertTrue(w.state_equals(there))

    def test_a_profile_of_some_steps_is_near_that_of_more_and_the_same_each_time(self):
        def seen(every):
            w, jvm = world("Digests")
            with w.profile(every) as p:
                w.run()
            return p
        more, some = seen(101), seen(1009)
        self.assertEqual(some.samples, seen(1009).samples)
        self.assertLess(abs(more.steps - some.steps), 2 * 1009)
        first = list(more.by())[0]
        self.assertEqual(first, list(some.by())[0])
        self.assertLess(abs(more.by()[first] - some.by()[first]), 0.02 * more.steps)


if __name__ == "__main__":
    unittest.main()

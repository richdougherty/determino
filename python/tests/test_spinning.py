"""What a run says that ended at its limit because a thread goes round and waits for another."""
import unittest

import determino
from support import CLASSES


class Spinning(unittest.TestCase):
    def ended(self, how, steps=300_000, memory="x86"):
        world = determino.World()
        world.java(CLASSES, "BusyWaits", arguments=[how], memory=memory)
        return world.run(max_steps=steps)

    def test_a_thread_that_polls_is_named_with_the_loop_and_what_it_reads(self):
        for memory in "plain", "x86", "arm":
            with self.subTest(memory):
                ended = self.ended("poll", memory=memory)
                self.assertEqual(ended.reason, "limit")
                told, = ended.diagnostics
                self.assertRegex(told, r"^poll is busy-waiting at BusyWaits\.poll:1[34], reading java\.util\.concurrent\.atomic\.AtomicBoolean@\d+\.value = 0$")

    def test_a_thread_that_gets_on_is_not(self):
        self.assertEqual(self.ended("work").diagnostics, [])

    def test_a_short_run_is_not_looked_at(self):
        self.assertEqual(self.ended("poll", steps=90_000).diagnostics, [])


if __name__ == "__main__":
    unittest.main()

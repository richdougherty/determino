"""What a run says that ended at its limit because a thread goes round and waits for another."""
import signal
import time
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
                self.assertRegex(told, r"^poll is busy-waiting at BusyWaits\.poll:15, reading java\.util\.concurrent\.atomic\.AtomicBoolean@\d+\.value = 0$")

    def test_the_loop_is_named_alike_wherever_in_it_the_run_ends(self):
        told = {tuple(self.ended("poll", steps=200_000 + more).diagnostics) for more in range(12)}
        self.assertEqual(len(told), 1, told)

    def test_a_thread_that_waits_for_the_clock_is_told_that_it_stands_still(self):
        ended = self.ended("clock")
        told, = ended.diagnostics
        self.assertRegex(told, r"^main is busy-waiting at BusyWaits\.\w+:\d+(, reading the JVM's last time = \d+)?, and time does not advance while it runs: pace=1 advances it by 1 ns per step$")
        world = determino.World()
        world.java(CLASSES, "BusyWaits", arguments=["clock"], pace=1)
        self.assertEqual(world.run(max_steps=300_000).reason, "idle")

    def test_a_thread_that_gets_on_is_not(self):
        self.assertEqual(self.ended("work").diagnostics, [])

    def test_a_short_run_is_not_looked_at(self):
        self.assertEqual(self.ended("poll", steps=90_000).diagnostics, [])

    @unittest.skipUnless(hasattr(signal, "setitimer"), "this computer has no timer that sends a signal")
    def test_a_signal_ends_a_long_run_and_the_world_goes_on(self):
        class Enough(Exception):
            pass

        def ends(*_):
            raise Enough

        world = determino.World()
        world.java(CLASSES, "SpinsOn", memory="plain")
        world.run(max_steps=1000)
        before = signal.signal(signal.SIGALRM, ends)
        try:
            signal.setitimer(signal.ITIMER_REAL, 0.2)
            begun = time.monotonic()
            with self.assertRaises(Enough):
                world.run(max_steps=10**12)
            self.assertLess(time.monotonic() - begun, 20)
        finally:
            signal.setitimer(signal.ITIMER_REAL, 0)
            signal.signal(signal.SIGALRM, before)
        self.assertEqual(world.run(max_steps=1000).reason, "limit")


if __name__ == "__main__":
    unittest.main()

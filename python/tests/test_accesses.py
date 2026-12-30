"""What a thread would touch on a stretch of its run, and where two threads' stretches meet."""
import unittest

import support

import determino
from determino import returns


class Accesses(unittest.TestCase):
    def started(self):
        world = determino.World()
        program = world.java(support.CLASSES, "Counter")
        program.thread("main").until("Counter.main:30")       # both are started, neither has run
        world.run(until={t: "Counter.add" for t in program.threads if t.name != "main"}, hold=["main"])
        return world, program, [t for t in program.threads if t.name.startswith("Thread-")]

    def test_two_threads_stretches_share_the_fields_both_store_and_the_monitor_both_take(self):
        world, program, (a, b) = self.started()
        before = world.state()
        first, second = a.accesses(returns("Counter.add")), b.accesses(returns("Counter.add"))
        self.assertEqual(world.state(), before)                # asked of a copy: the world stays as it is
        self.assertTrue(first.reached and second.reached)
        self.assertRegex(repr(first), r"^<Thread-0: \d+ places in \d+ steps>$")
        shared = first.conflicts_with(second)
        names = [s.name.split(".")[-1] if "." in s.name else "monitor" for s in shared]
        self.assertEqual(sorted(names), ["monitor", "with", "without"], shared)
        without = next(s for s in shared if s.name.endswith(".without"))
        self.assertEqual((without.first.loads, without.first.stores, without.first.first), (1, 1, "Counter.add:9"))
        self.assertEqual(without.first, without.second)
        self.assertRegex(str(without), r"^Counter@\d+\.without: loads 1, stores 1 from Counter.add:9 \| loads 1, stores 1 from")
        monitor = next(s for s in shared if "." not in s.name)
        self.assertEqual((monitor.first.monitor, monitor.first.loads), (2, 0))
        # What only one of them touches, and what each made for itself, is not among it.
        self.assertFalse([s for s in shared if "Thread" in s.name], shared)

    def test_a_stretch_that_does_not_reach_its_point_says_so(self):
        world, program, (a, b) = self.started()
        short = a.accesses(returns("Counter.add"), max_steps=3)
        self.assertEqual((short.reached, short.steps), (False, 3))
        self.assertRegex(repr(short), r"point not reached>$")
        # A thread that only reads a value shares nothing with another that only reads it.
        self.assertEqual(short.conflicts_with(short), [s for s in short.conflicts_with(short) if s.first.stores or s.first.monitor])

    def test_the_debugger_lists_what_a_thread_would_touch_and_where_two_meet(self):
        from determino.debugger import Debugger
        world, program, (a, b) = self.started()
        said = []
        d = Debugger(world, None, said.append)
        d.command("thread Thread-0")
        del said[:]
        d.command("accesses returns Counter.add")
        self.assertRegex(said[0], r"^\d+ steps$")
        self.assertEqual([line.split(": ")[1] for line in said[1:]],
                         ["monitor 2 from Counter.add:6", "loads 1, stores 1 from Counter.add:7", "loads 1, stores 1 from Counter.add:9"])
        del said[:]
        d.command("conflicts Thread-1 returns Counter.add")
        self.assertEqual(len(said), 3, said)
        self.assertRegex(said[2], r"^Counter@\d+\.without: loads 1, stores 1 from Counter.add:9 \| loads 1, stores 1 from Counter.add:9$")
        del said[:]
        d.command("conflicts Thread-1")
        d.command("accesses")
        self.assertRegex(said[0], "^conflicts THREAD POINT")
        self.assertRegex(said[1], "^accesses POINT")


if __name__ == "__main__":
    unittest.main()

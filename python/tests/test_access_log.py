"""The loads and stores of a field, listed after a run (`World.access_log`)."""

import unittest

from support import CLASSES

import determino


def done(entries):
    """What each access did, without where."""
    return [(e.access.name, e.access.op, e.loaded, e.stored, e.is_stale) for e in entries]


class AccessLog(unittest.TestCase):
    def test_a_lost_update_is_seen_in_the_values(self):
        w = determino.World()
        w.history = True
        main = w.java(CLASSES, "Counter").threads[0]
        a, b = main.process.begin_all("Thread-0", "Thread-1")
        # The first loads, and the other one adds in between.
        a.until("store Counter.without")
        w.run(hold=[a])
        w.run()
        console = w.machines[0].console
        possible = w.possible_steps()
        log = w.access_log("Counter.without")
        self.assertEqual(
            done(log),
            [
                ("Thread-0", "load", "0", None, False),
                ("Thread-1", "load", "0", None, False),
                ("Thread-1", "store", None, "1", False),
                ("Thread-0", "store", None, "1", False),
                ("main", "load", "1", None, False),
            ],
            "\n".join(map(str, log)),
        )
        self.assertRegex(str(log[2]), r"^\d+  Thread-1  store Counter@\d+\.without: 1  at Counter\.add:9$")
        self.assertEqual([e.access.step for e in log], sorted(e.access.step for e in log))
        # Only one kind; and the world is as it was, and its other values aren't listed.
        self.assertEqual(done(w.access_log("store Counter.without")), done(log)[2:4])
        self.assertEqual((w.machines[0].console, w.possible_steps()), (console, possible))
        self.assertEqual({e.name.split(".")[1] for e in w.access_log("Counter.with")}, {"with"})
        self.assertEqual(w.access_log("Counter.none"), [])

    def test_a_load_of_an_older_value_is_stale(self):
        w = determino.World()
        w.history = True
        main = w.java(CLASSES, "Counter", memory="x86").threads[0]
        a, _ = main.process.begin_all("Thread-0", "Thread-1")
        # The store waits in the store buffer of the first.
        a.until("store Counter.without")
        a.step()
        w.run(hold=[a])
        entries = [e for e in w.access_log("Counter.without") if e.access.name == "Thread-1"]
        self.assertEqual(done(entries)[0], ("Thread-1", "load", "0", None, True))
        self.assertIn(", stale  at Counter.add:9", str(entries[0]))

    def test_a_load_before_a_deferred_store_is_done_is_stale(self):
        w = determino.World()
        w.history = True
        main = w.java(CLASSES, "Counter", memory="arm").threads[0]
        a, _ = main.process.begin_all("Thread-0", "Thread-1")
        a.until("store Counter.without").defer()
        w.run(hold=[a])
        entries = [e for e in w.access_log("Counter.without") if e.access.name == "Thread-1"]
        self.assertEqual(done(entries)[0], ("Thread-1", "load", "0", None, True))

    def test_an_analysis_in_parts_has_what_the_single_calls_have(self):
        w = determino.World()
        with self.assertRaises(determino.NotModelled):
            w.analyze(races=True)
        w.history = True
        main = w.java(CLASSES, "Counter", memory="arm").threads[0]
        w.detect_races(include_potential=True)
        a, _ = main.process.begin_all("Thread-0", "Thread-1")
        a.until("store Counter.without").defer()
        w.run()
        analysis = w.analyze(potential_races=True, stale_loads=True, access_log=["Counter.without"])
        self.assertFalse(analysis.advance(1))
        self.assertFalse(analysis.is_done)
        def found(world):
            return [str(all) for all in (world.races(), world.potential_races(), world.lost_updates(), world.stale_loads(),
                                         world.access_log("Counter.without"))]

        before = found(w)
        w.history = False
        self.assertTrue(analysis.advance())
        self.assertEqual((analysis.steps, analysis.is_done), (analysis.total_steps, True))
        self.assertEqual(found(analysis.world), before)
        self.assertTrue(all(".without" in before[i] for i in (0, 3, 4)), before)
        for wrong in (lambda: w.analyze(), lambda: analysis.advance(0)):
            with self.assertRaises(ValueError):
                wrong()

    def test_stale_loads_are_found_without_naming_a_field(self):
        for memory in "x86", "arm", "power", "riscv", "plain":
            with self.subTest(memory):
                w = determino.World()
                w.history = True
                main = w.java(CLASSES, "Counter", memory=memory).threads[0]
                a, _ = main.process.begin_all("Thread-0", "Thread-1")
                at_store = a.until("store Counter.without")
                a.step() if memory in ("x86", "plain") else at_store.defer()
                w.run(hold=[a])
                w.run()
                found = w.stale_loads()
                if memory == "plain":
                    self.assertEqual(found, [])
                    continue
                [one] = [s for s in found if s.name.startswith("Counter@")]
                self.assertEqual((one.load.name, one.loaded, one.store.name, one.stored, one.times), ("Thread-1", "0", "Thread-0", "1", 1))
                self.assertLess(one.store.step, one.load.step)
                self.assertRegex(str(one), r"^Counter@\d+\.without: Thread-1 loaded 0 at Counter\.add:9, step \d+, "
                                           r"but Thread-0 had stored 1 at Counter\.add:9, step \d+$")
        with self.assertRaisesRegex(ValueError, "no history recorded"):
            determino.World().stale_loads()

    def test_a_compare_and_swap_has_both_values(self):
        w = determino.World()
        w.history = True
        w.java(CLASSES, "Updates")
        w.run()
        swaps = [e for e in w.access_log("swap java.util.concurrent.atomic.AtomicInteger.value") if "Updates" in e.access.location]
        self.assertTrue(swaps)
        for e in swaps:
            self.assertIn(int(e.stored) - int(e.loaded), (1, 2), str(e))
            self.assertIn(f"{e.loaded} -> {e.stored}", str(e))


if __name__ == "__main__":
    unittest.main()

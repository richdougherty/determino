"""Races of one package, a stop that asks first, a list of the times at a point, and a run for each with that thread held."""

import unittest

from support import CLASSES

import determino


class Traced(unittest.TestCase):
    def test_races_are_filtered_by_package_and_reported_by_field(self):
        w = determino.World()
        w.java(CLASSES, "Races")
        w.detect_races()
        w.run()
        # The guest has no package: its own name is the prefix, and the list's races count by where Races calls it.
        mine = w.races("Races")
        self.assertTrue(any(r.name == "Races.plain" for r in mine))
        self.assertTrue(any("ArrayList" in r.first.location for r in mine))
        self.assertEqual(w.races("java.util"), [r for r in w.races() if "java.util." in str(r)])
        self.assertEqual(w.races("org.nowhere"), [])
        report = w.races_report("Races")
        self.assertRegex(report, r"\d+  Races\.plain: (load|store) at Races\.\S+ \| (load|store) at Races\.")
        self.assertRegex(report, r"\d+ kinds? of data race\n")
        self.assertEqual(w.races_report("org.nowhere"), "0 kinds of data race\n0 updates that can be lost")

    def test_a_report_says_that_the_program_ended_with_an_exception(self):
        w = determino.World()
        w.java(CLASSES, "BusyWaits")
        w.detect_races()
        w.run()
        self.assertEqual(w.races_report("BusyWaits").splitlines()[-1], 'uncaught exception, so the report may be incomplete: Exception in thread "main" '
                         "java.lang.ArrayIndexOutOfBoundsException: Index 0 out of bounds for length 0")

    def test_lost_updates_are_filtered_by_package(self):
        w = determino.World()
        w.java(CLASSES, "Updates")
        w.detect_races()
        w.run()
        self.assertTrue(w.lost_updates())
        self.assertEqual(w.lost_updates("Updates"), w.lost_updates())
        self.assertEqual(w.lost_updates("org.nowhere"), [])
        self.assertIn("another's store at", w.races_report())

    def test_a_stop_can_ask_about_values_first(self):
        w = determino.World()
        w.java(CLASSES, "Delays")
        thread = w.run_to("Delays.record", when=lambda t: "second" in t.evaluate("customer"))
        self.assertEqual((thread.name, thread.evaluate("customer")), ("ann", "ann's second"))
        with self.assertRaises(determino.NotReached):
            w.copy().run_to("Delays.record", when=lambda t: False, next_hit=True)
        # `run` takes it too, and a thread that was sent past a point stops at the next one that is wanted.
        w = determino.World()
        machine = w.java(CLASSES, "Delays")
        asked = []
        ended = w.run(until=["Delays.record", "Delays.inStock"], when=lambda t: asked.append(t.name) or len(asked) == 3)
        self.assertEqual((ended.reason, len(asked)), ("reached", 3))
        self.assertEqual(w.run(until="Delays.record", when=lambda t: False).reason, "idle")
        self.assertEqual(machine.console.strip(), "sold 1, stock 0")
        # With `hold_at`: only the clerk with the second customer is held, and the run goes on to its end without that sale.
        w = determino.World()
        machine = w.java(CLASSES, "Delays")
        ended = w.run(hold_at="Delays.record", when=lambda t: "second" in t.evaluate("customer"))
        self.assertEqual([t.name for t in ended.held], ["ann"])

    def test_each_time_at_a_point_with_that_thread_late(self):
        w = determino.World()
        machine = w.java(CLASSES, "Delays")
        said = lambda world: (world.run(), world.machines[0].console.strip())[1]
        runs = w.each_delayed_hit("Delays.record", said)
        self.assertEqual(runs.baseline, "sold 1, stock 0")
        # Three times at record in the plain run? No: the first clerk alone, then one of the two; the other finds no stock.
        self.assertEqual([r.number for r in runs.runs], [1, 2])
        self.assertFalse(runs.cut)
        # Late at the second: the other clerk has checked meanwhile and sells too.
        self.assertEqual([(r.number, r.outcome) for r in runs.different], [(2, "sold 2, stock -1")])
        self.assertRegex(str(runs), r"2 runs with one hit delayed, 1 differs from the baseline 'sold 1, stock 0'\n  hit 2, \w+ held at ")
        # Only some times, and not more than asked.
        self.assertEqual(len(w.each_delayed_hit("Delays.record", said, when=lambda t: t.name == "nobody").runs), 0)
        few = w.each_delayed_hit("Delays.record", said, most=1)
        self.assertEqual((len(few.runs), few.cut), (1, True))
        self.assertEqual(machine.console, "")
        # A sweep whose point is never reached says why; one whose hits were not wanted has nothing to say.
        self.assertEqual((runs.unreached, w.each_delayed_hit("Delays.record", said, when=lambda t: False).unreached), (None, None))
        wrong = w.each_delayed_hit("Delays.recort", said)
        self.assertEqual(wrong.unreached, "the point was not reached; Delays has no method recort: did you mean record?; "
                         "the program on machine 0 has exited with status 0")
        self.assertEqual(str(wrong), f"0 runs with one hit delayed, 0 differ from the baseline 'sold 1, stock 0'; {wrong.unreached}")

    def test_a_nested_class_is_named_with_a_dot_or_a_dollar_sign(self):
        w = determino.World()
        w.java(CLASSES, "Escapes")
        for name in ("Escapes$Late", "Escapes.Late", "Late"):
            ended = w.copy().run(until=f"new {name}")
            self.assertIsNotNone(ended.thread, name)
            at = ended.thread.until(f"{name}.<init>")
            self.assertTrue(at.on_stack(f"{name}.<init>"), name)
            self.assertIsNotNone(w.copy().run(until=f"store {name}.limit").thread, name)

    def test_a_run_whose_other_threads_are_busy_during_the_delay_shows_in_its_steps(self):
        w = determino.World()
        w.java(CLASSES, "Delays", arguments=["asks"])
        said = lambda world: (world.run(), world.machines[0].console.strip())[1]
        runs = w.each_delayed_hit("Delays.record", said, max_steps=300_000)
        # Every run ends the same. In the last, bob asks again and again whether ann's sale is written down.
        self.assertEqual((runs.baseline, runs.different), ("sold 1, stock 0", []))
        quiet, busy = [r.other_steps for r in runs.runs]
        self.assertLess(quiet, 30_000)
        self.assertEqual(busy, 300_000)
        self.assertEqual([r.number for r in runs.outliers], [2])
        self.assertRegex(str(runs), r"0 differ from .*\n  hit 2, \w+ held at Delays\.record:\d+: other threads took 300,000 steps$")

    def test_a_sweep_says_that_the_held_thread_had_the_lock_of_the_others(self):
        w = determino.World()
        w.java(CLASSES, "Delays")
        said = lambda world: (world.run(), world.machines[0].console.strip())[1]
        # The first clerk is alone; the second has the shop's lock at this store, and the other clerk can't even look at the stock.
        runs = w.each_delayed_hit("store Delays.sold", said, when=lambda t: t.name != "main")
        self.assertEqual((runs.different, [(len(r.blocked_threads), r.thread in r.blocked_threads) for r in runs.runs]), ([], [(0, False), (1, False)]))
        self.assertEqual(runs.blocking_hits, runs.runs[1:])
        self.assertRegex(str(runs), r"\n  in 1 of 2 runs, the delayed thread held a lock that other threads waited for \(blocking_hits\): hit \d; thread (ann|bob)$")
        # Between the two locks nobody has it.
        self.assertEqual(w.each_delayed_hit("Delays.record", said).blocking_hits, [])

    def test_a_sweep_shows_each_hit_tells_as_it_goes_and_is_divided_among_processes(self):
        w = determino.World()
        w.java(CLASSES, "Delays")
        said = lambda world: (world.run(), world.machines[0].console.strip())[1]
        customer = lambda t: t.evaluate("customer")
        told = []
        whole = w.each_delayed_hit("Delays.record", said, show=customer, on_run=told.append)
        self.assertEqual(told, whole.runs)
        self.assertEqual([(r.number, r.shown) for r in told], [(1, "ann's customer"), (2, "ann's second")])
        self.assertRegex(str(whole), r"\n  hit 2, ann held at Delays\.record:\d+ \(ann's second\): 'sold 2, stock -1'$")
        self.assertEqual(whole.outliers, [])
        # The hits keep their numbers in a shard, and `when` chooses before the shards are dealt.
        self.assertEqual([[r.number for r in w.each_delayed_hit("Delays.record", said, shard=(k, 2)).runs] for k in (1, 2)], [[1], [2]])
        second = w.each_delayed_hit("Delays.record", said, when=lambda t: "second" in customer(t), shard=(1, 2))
        self.assertEqual([r.number for r in second.runs], [2])
        with self.assertRaisesRegex(ValueError, "expected \(index, total\)"):
            w.each_delayed_hit("Delays.record", said, shard=(0, 2))

    def test_a_trace_lists_each_time_at_a_point_with_what_is_asked(self):
        w = determino.World()
        machine = w.java(CLASSES, "Delays")
        hits = w.trace("Delays.record", show=lambda t: t.evaluate("customer"))
        self.assertEqual([(h.number, h.thread, h.shown) for h in hits][0], (1, "ann", "ann's customer"))
        self.assertEqual(len(hits), 2)
        self.assertRegex(str(hits[0]), r"^   1  step \d+ +ann +Delays\.record:11  ann's customer$")
        self.assertLess(hits[0].step, hits[1].step)
        # What can't be worked out is said, and the trace goes on; `when` leaves times out but they count.
        broken = w.trace("Delays.record", show=lambda t: t.evaluate("nobody"))
        self.assertRegex(str(broken[1].shown), "^ValueError: ")
        self.assertEqual([h.number for h in w.trace("Delays.record", when=lambda t: "second" in t.evaluate("customer"))], [2])
        self.assertEqual(len(w.trace(["Delays.record", "Delays.inStock"], most=3)), 3)
        self.assertEqual(machine.console, "")


if __name__ == "__main__":
    unittest.main()

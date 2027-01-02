"""How a run ended: which threads took its steps, how far time went, and the words for where everything stands."""
import pathlib
import unittest

from support import CLASSES, world

import determino

DEBUGGED = pathlib.Path(__file__).resolve().parents[2] / "tests" / "guests" / "debugged"


class Ends(unittest.TestCase):
    def test_a_run_that_a_timer_keeps_alive_says_which_thread_took_the_steps_and_how_far_time_went(self):
        w, jvm = world("Sweeps")
        sweeper = jvm.begin("sweeper")
        # A short run may be one of many: what takes long isn't looked for.
        self.assertNotIn("leaked", repr(w.run(max_steps=20_000)))
        ended = w.run(max_steps=200_000)
        self.assertEqual(ended.reason, "limit")
        busiest, steps = ended.steps_by_thread[0]
        self.assertEqual((busiest.name, busiest.who), ("sweeper", sweeper.who))
        self.assertGreater(steps, ended.steps // 2)
        # Half a minute for each time round, and each takes some tens of steps.
        self.assertGreater(ended.seconds, 3600)
        self.assertRegex(repr(ended), r"^<limit after \d+ steps: \d+% sweeper.*; [\d.e+]+ s of the world's time; main is leaked: .*>$")
        # With time held the same run rests, and nothing is said of where steps went.
        rests = w.run(hold=["time"], max_steps=20_000)
        self.assertEqual((rests.reason, rests.seconds), ("idle", 0.0))
        self.assertRegex(repr(rests), r"^<idle after \d+ steps; main is leaked: .*>$")

    def test_a_stuck_program_ends_its_run_though_the_cleaner_of_the_jdk_looks_every_minute(self):
        w, jvm = world("Stuck", arguments=["both"])
        ended = w.run()
        self.assertIn("Common-Cleaner", [t.name for t in w.threads])
        self.assertEqual((ended.reason, w.stop_reason().kind), ("idle", "waits"))
        self.assertLess(ended.steps, 5_000_000)
        # Whoever wants to see the thread go round names it.
        [cleaner] = [t for t in w.threads if t.name == "Common-Cleaner"]
        self.assertEqual(w.run(only=[cleaner], max_steps=2_000).reason, "limit")

    def test_time_goes_by_as_far_as_it_is_told_to(self):
        w, jvm = world("Sweeps")
        jvm.begin("sweeper")
        w.run(hold=["time"])
        swept = lambda: jvm.static_field("Sweeps.sweeps")
        self.assertEqual(swept(), 0)
        # The sleep of half a minute doesn't end within twenty seconds, and does within the next twenty.
        self.assertEqual(w.advance_time(20).seconds, 20)
        self.assertEqual(swept(), 0)
        self.assertEqual(w.advance_time(20).seconds, 20)
        self.assertEqual(swept(), 1)
        self.assertGreaterEqual(w.advance_time(65).seconds, 65)
        self.assertEqual(swept(), 3)

    def test_threads_that_begin_later_are_held_by_name_and_so_they_are_when_the_run_is_done_again(self):
        w = determino.World()
        w.java(str(DEBUGGED / "files"), "shop.Till")
        w.history = True
        before = w.copy()
        self.assertEqual(w.run(hold=["oth*"]).reason, "idle")
        self.assertIn("other: can go", w.where())
        self.assertRegex(w.where(), r"(?m)^main: waiting")
        self.assertTrue(any(line.endswith(" hold-named oth*") for line in w.script()), w.script())
        before.replay(w.script())
        self.assertEqual(before.where(), w.where())
        w.run(hold=["[xyz]*"])
        self.assertEqual(w.threads, [])
        for wrong in (determino.begins(), determino.ENDS):
            with self.assertRaisesRegex(ValueError, "expected a thread name or pattern, not a point"):
                w.run(hold=[wrong])

    def test_threads_are_held_by_name_or_pattern_and_a_run_goes_past_where_it_stands(self):
        w = determino.World()
        jvm = w.java(str(DEBUGGED / "files"), "shop.Till")
        main = jvm.threads[0]
        other = jvm.begin("other")
        self.assertTrue(main.on_stack("Till.main") and main.on_stack("shop.Till.main") and not main.on_stack("Till.pay"))
        # Held by a pattern, the other thread stays where it began while main ends.
        w.run(hold=["oth*"])
        self.assertEqual([t.name for t in w.threads if t.can_go], ["other"])
        self.assertIn("other: can go", w.where())
        self.assertRegex(w.where(), r"(?m)^main: waiting.*; in shop\.Till\.main:37$")
        with self.assertRaisesRegex(ValueError, r"nobody: expected a thread, .* or the name of a live thread \(.*other.*\)"):
            w.run(hold=["nobody"])
        # It stands at the entry of its method: a run to that point ends at once, and with `again` at the next call of it.
        w.run(until="Till.pay", only=[other])
        self.assertTrue(other.on_stack("Till.pay:14"), w.where())
        self.assertEqual(w.run(until={other: "Till.pay"}).steps, 0)
        self.assertEqual(w.run(until={other: "Till.pay"}, next_hit=True).reason, "idle")

    def test_a_run_stops_where_a_thread_starts_or_interrupts_another_or_parks(self):
        w, jvm = world("HandsOver", arguments=["park"])
        for point in determino.starts("Thread-0"), "interrupts Thread-0":
            self.assertEqual(w.copy().run_to(point).name, "main")
        self.assertEqual(w.run(until=determino.unparks("main")).reason, "idle")
        w, jvm = world("Parks", arguments=["park"])
        self.assertEqual(w.run_to(determino.parks()).next_step.split()[0], "park")

    def test_points_are_given_to_threads_by_name_or_pattern_and_to_those_that_start_later(self):
        # Both threads come to this lock, `left-first` first; neither lives when the run begins.
        both = "CountDownLatch.countDown", "CountDownLatch.await"
        w, jvm = world("Embrace")
        for until, name in (({"right-first": both}, "right-first"), ({"left*": both}, "left-first"),
                            # The same point for two: each stops at its own entry.
                            ({"nobody": both, "right-*": both}, "right-first")):
            w2 = w.copy()
            ended = w2.run(until=until)
            self.assertEqual((ended.reason, ended.thread and ended.thread.name), ("reached", name), ended)
            # Now it lives, and the name is that thread's.
            self.assertEqual(w2.run(until=until).steps, 0)
        # The thread stands at a point that is for others, and at another one, which is for it.
        w2 = w.copy()
        line = w2.run_to({"left-*": "CountDownLatch.await"}).calls[0].line
        ended = w.copy().run(until={"nobody*": "CountDownLatch.await", "left-*": f"CountDownLatch.await:{line}"})
        self.assertEqual((ended.reason, ended.thread and ended.thread.name), ("reached", "left-first"), ended)
        held = w.copy().run(hold_at={"left-first": "CountDownLatch.await"})
        self.assertEqual([t.name for t in held.held], ["left-first"])
        ended = w.copy().run(until={"middle-*": both})
        self.assertEqual((ended.reason, ended.diagnostics), ("idle", ["no live thread is named middle-*"]))
        with_history = w.copy()
        with_history.history = True
        with_history.run()
        with self.assertRaisesRegex(ValueError, "middle: expected the name of a live thread"):
            with_history.reverse_continue({"middle": "CountDownLatch.await"})

    def test_a_run_that_comes_to_no_point_says_which_name_nothing_has(self):
        w = determino.World()
        jvm = w.java(str(DEBUGGED / "files"), "shop.Till")
        other = jvm.begin("other")
        # Its main thread throws, and the program ends: with another thread at a halt it can't.
        w.run(until="new IllegalStateException", hold=[other])
        points = {
            "Till.pai": "Till has no method pai: did you mean pay?",
            "Tills.pay": "class Tills is not loaded: did you mean Till?",
            "shop.till.pay": "class shop.till is not loaded: did you mean shop.Till?",
            "Till.pay(J)V": "Till has no pay with descriptor (J)V; found (Ljava/lang/String;I)V",
            "Till.hashCode": "Till does not declare hashCode; defined in java.lang.Object.hashCode",
            "Till.pay:99": "Till.pay has no code at line 99; valid lines are 14 to 18",
            "store Till.balanse": "Till has no field balanse: did you mean balance?",
            "new Quux": "class Quux is not loaded",
            "returns Till.quux": "Till has no method quux",
        }
        for point, hint in points.items():
            ended = w.copy().run(until=point, hold=["main"])
            self.assertEqual((ended.reason, ended.diagnostics), ("idle", [hint]), point)
            self.assertTrue(repr(ended).endswith(f" steps; {hint}>"), ended)
        # One that is only never reached is right as it is, and so is a run without points.
        for right in ("Till.main", "Till:14", "Till.pay:14", "store Till.balance", "Runnable.run"):
            self.assertEqual(w.copy().run(until=right, hold=["other", "main"]).diagnostics, [], right)
        self.assertEqual(w.copy().run().diagnostics, [])
        with self.assertRaisesRegex(determino.NotReached, "did not reach .*: did you mean pay\\?"):
            jvm.thread("other").until("Till.pai")

    def test_a_run_that_comes_to_no_point_says_what_became_of_its_threads_and_program(self):
        w = determino.World()
        jvm = w.java(str(DEBUGGED / "files"), "shop.Till")
        other = jvm.begin("other")
        self.assertIn("other was held", w.copy().run(until={other: "Till.pay"}, hold=other).diagnostics)
        self.assertIn("other was held", w.copy().run(until={other: "Till.pay"}, hold="oth*").diagnostics)
        self.assertIn("other was held", w.copy().run(until={other: "Till.pay"}, only=jvm.main).diagnostics)
        done = w.copy()
        self.assertFalse(done.run(until="begins nobody"))
        said = done.run(until={other: "Till.pay"}).diagnostics
        self.assertEqual(said, ["other has ended",
                                 'the console of machine 0 says: Exception in thread "main" java.lang.IllegalStateException: closed',
                                 "the program on machine 0 has exited with status 1"])
        # One that didn't start says so on its console only.
        with self.assertRaisesRegex(determino.NotReached, "the console of machine 0 says: Error: Could not find or load main class shop.Tills;"):
            determino.World().java(str(DEBUGGED / "files"), "shop.Tills").begin("other")
        # A run that has no point to reach, or reaches one, has nothing to explain.
        self.assertEqual(([], []), (w.copy().run().diagnostics, w.run(until="Till.pay").diagnostics))

    def test_a_list_given_as_one_string_is_an_error_and_not_a_list_of_letters(self):
        with self.assertRaisesRegex(TypeError, r"arguments='fast': expected a list of strings, such as \['fast'\]"):
            determino.World().java(str(DEBUGGED / "files"), "shop.Till", arguments="fast")
        with self.assertRaisesRegex(TypeError, "options='-Dfast=1'"):
            determino.World().java(str(DEBUGGED / "files"), "shop.Till", options="-Dfast=1")

    def test_a_run_that_waits_for_what_a_held_thread_has_says_so(self):
        w, jvm = world("Counter")
        first, second = jvm.begin_all("Thread-0", "Thread-1")
        first.until("store Counter.with")
        ended = w.copy().run(until={second: "returns Counter.add"}, hold=[first])
        self.assertEqual(ended.reason, "blocked")
        self.assertRegex("; ".join(ended.diagnostics), r"^Thread-1 is waiting for Counter@\d+, held by Thread-0, which is not runnable$")
        # The same if only one is to run; and nothing if the thread that has it may go on.
        with self.assertRaisesRegex(determino.NotReached, "held by Thread-0, which is not runnable"):
            second.until("returns Counter.add")
        self.assertEqual(w.run().diagnostics, [])

    def test_a_run_whose_threads_a_held_one_blocks_ends_though_timers_go_on(self):
        w, jvm = world("Counter")
        first, second = jvm.begin_all("Thread-0", "Thread-1")
        first.until("store Counter.with")
        # On another machine something wakes up every half a minute, for ever.
        w.java(CLASSES, "Sweeps").begin("sweeper", hold=[first, second])
        ended = w.copy().run(until={second: "returns Counter.add"}, hold=[first], max_steps=100_000)
        self.assertEqual(ended.reason, "blocked", ended)
        self.assertLess(ended.seconds, 1)
        # A point for any thread, or for one that nothing blocks, can still be reached.
        self.assertEqual(w.copy().run(until="returns Counter.add", hold=[first], max_steps=20_000).reason, "limit")
        self.assertEqual(w.copy().run(until={second: "returns Counter.add"}, max_steps=100_000).reason, "reached")


if __name__ == "__main__":
    unittest.main()

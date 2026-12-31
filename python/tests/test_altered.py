"""A call that returns at once or is made twice, and a run for each call of a method in which that happens to one."""
import unittest

from support import world


def said(world):
    world.run()
    return world.machines[0].console.splitlines()


PLAIN = "sum 111, 0 lost, weight 1.5, stamp 12 at 7"


class Altered(unittest.TestCase):
    def after(self, method, does, *, arguments=()):
        w, jvm = world("Letters", arguments=list(arguments))
        does(w.run_to(method))
        return said(w)

    def test_a_method_returns_at_once(self):
        self.assertEqual(said(world("Letters")[0]), [PLAIN])
        # Nothing given: false, so the sender knows.
        self.assertEqual(self.after("Letters.send", lambda t: t.force_return()), ["sum 110, 1 lost, weight 1.5, stamp 12 at 7"])
        self.assertEqual(self.after("Letters.send", lambda t: t.force_return(True)), ["sum 110, 0 lost, weight 1.5, stamp 12 at 7"])

    def test_values_of_each_kind_are_returned(self):
        self.assertEqual(self.after("Letters.weight", lambda t: t.force_return(2)), [PLAIN.replace("1.5", "2.0")])
        self.assertEqual(self.after("Letters.stamp", lambda t: t.force_return(1 << 40)), [f"sum 111, 0 lost, weight 1.5, stamp {1 << 40} at 0"])
        self.assertEqual(self.after("Letters.title", lambda t: t.force_return("total")), [PLAIN.replace("sum", "total")])
        self.assertEqual(self.after("Letters.title", lambda t: t.force_return()), [PLAIN.replace("sum", "null")])

    def test_a_synchronized_method_does_without_its_lock_or_gives_it_back(self):
        # `main` takes the same lock afterwards.
        self.assertEqual(self.after("Letters.read", lambda t: t.force_return()), [PLAIN.replace("111", "110")])

        def within(thread):
            thread.until("store Letters.sum")
            self.assertEqual([m.owner for m in thread.machine._world.monitors() if m.owner], [thread])
            thread.force_return()
        self.assertEqual(self.after("Letters.read", within), [PLAIN.replace("111", "110")])

    def test_a_new_text_outlives_a_garbage_collection_and_the_point_is_not_reached_again(self):
        w, jvm = world("Letters", gc=True)
        thread = w.run_to("Letters.title")
        thread.force_return("total")
        w.machines[0].processes[0].collect()
        self.assertFalse(thread.is_at("Letters.title"))
        self.assertIsNone(w.run("Letters.title").thread)
        self.assertEqual(w.machines[0].console.splitlines(), [PLAIN.replace("sum", "total")])

    def test_what_can_not_return_is_said(self):
        w, _ = world("Letters")
        thread = w.run_to("Letters.read")
        with self.assertRaisesRegex(ValueError, "^Letters.read returns nothing$"):
            thread.force_return(3)
        thread = w.run_to("Letters.title")
        with self.assertRaisesRegex(ValueError, "^what Letters.title returns is java.lang.String, cannot be 3$"):
            thread.force_return(3)
        w, _ = world("Letters")
        thread = w.run_to("Letters.blocks").until("store Letters.sum")
        with self.assertRaisesRegex(ValueError, "a synchronized block$"):
            thread.force_return()
        # Nothing has changed.
        self.assertEqual(said(w), [PLAIN])

    def test_a_call_is_made_twice(self):
        self.assertEqual(self.after("Letters.read", lambda t: t.repeat_call()), [PLAIN.replace("111", "112")])
        self.assertEqual(self.after("Letters.send", lambda t: t.repeat_call()), [PLAIN.replace("111", "112")])
        # A long, and arguments with two slots.
        self.assertEqual(self.after("Letters.stamp", lambda t: t.repeat_call()), [PLAIN])
        self.assertEqual(self.after("Letters.weight", lambda t: t.repeat_call()), [PLAIN])
        # The first throws, so there is no second.
        self.assertEqual(self.after("Letters.refuses", lambda t: t.repeat_call(), arguments=["x"]), [PLAIN, "refused 1, 1"])

    def test_only_a_method_s_beginning_can_be_made_twice(self):
        w, _ = world("Letters")
        thread = w.run_to("store Letters.sum")
        with self.assertRaisesRegex(ValueError, "not at the beginning of a method"):
            thread.repeat_call()
        self.assertEqual(said(w), [PLAIN])

    def test_a_call_is_made_by_another_thread_while_the_first_goes_on(self):
        w, _ = world("Letters")
        main = w.run_to("Letters.send")
        late = main.detach_call(return_value=True)
        self.assertEqual((late.name, late.next_step.split(" ")[0]), ("detached call", "own"))
        # The other letters overtake the first, and the last one ends the reading: it is still in the queue then.
        w.run(hold=[late])
        self.assertEqual(w.machines[0].console.splitlines(), [PLAIN.replace("111", "110")])
        w, _ = world("Letters")
        reader = w.run_to("Letters.read", when=lambda t: t.calls[0].locals[0] == 10)
        late = reader.detach_call()
        w.run()
        self.assertEqual(w.machines[0].console.splitlines(), [PLAIN])

    def test_each_hit_has_any_change(self):
        w, _ = world("Letters")

        def loses_ten(t):
            return t.force_return() if t.calls[0].locals[0] == 10 else t.repeat_call()
        letters = w.each_altered_hit("Letters.read", loses_ten, lambda w: said(w)[0].split(",")[0])
        self.assertEqual((letters.baseline, [r.outcome for r in letters.runs]), ("sum 111", ["sum 112", "sum 101", "sum 211"]))
        self.assertRegex(str(letters), r"^3 runs with one hit altered, 3 differ from the baseline 'sum 111'\n  hit 1, reader at Letters.read:")

    def test_what_can_not_be_detached_changes_nothing(self):
        w, _ = world("Letters")
        thread = w.run_to("Letters.title")
        before = [t.who for t in w.threads]
        with self.assertRaisesRegex(ValueError, "cannot be 3$"):
            thread.detach_call(return_value=3)
        thread.until("returns Letters.title")
        with self.assertRaisesRegex(ValueError, "not at the beginning of a method"):
            thread.detach_call()
        self.assertEqual([t.who for t in w.threads], before)
        self.assertEqual(said(w), [PLAIN])

    def test_a_history_goes_back_over_both(self):
        w, _ = world("Letters")
        w.history = True
        w.run_to("Letters.send").force_return("x" == "x")
        w.run_to("Letters.read").repeat_call()
        first = said(w)
        self.assertEqual(first, [PLAIN.replace("111", "120")])
        self.assertIsNotNone(w.reverse_continue("Letters.main"))
        w.replay_continue()
        self.assertEqual(w.machines[0].console.splitlines(), first)

    def test_each_call_is_skipped_in_a_run_of_its_own(self):
        start, _ = world("Letters")
        runs = start.each_skipped_call("Letters.read", lambda w: said(w)[0].split(",")[0], show=lambda t: t.calls[0].locals[0])
        self.assertEqual(runs.baseline, "sum 111")
        self.assertEqual([(r.number, r.thread, r.shown, r.outcome) for r in runs.different],
                         [(1, "reader", 1, "sum 110"), (2, "reader", 10, "sum 101"), (3, "reader", 100, "sum 11")])
        self.assertRegex(str(runs), r"^3 runs with one call skipped, 3 differ from the baseline 'sum 111'\n  hit 1, reader at Letters\.read:\d+ \(1\): 'sum 110'\n")
        # The last letter is the end: without it the reader waits for ever, unless the sender hears of it.
        lost = start.each_skipped_call("Letters.send", lambda w: (said(w), len(w.threads))[1], return_value=True)
        self.assertEqual([r.number for r in lost.different], [4])

    def test_each_wait_ends_for_no_reason_in_a_run_of_its_own(self):
        w, _ = world("Letters")
        ways = []
        runs = w.each_spurious_wakeup(lambda w: said(w)[0].split(",")[0], package="Letters", on_run=ways.append)
        # The program waits in loops, so it bears each. Those of the JVM's own threads are left out.
        self.assertEqual([], runs.different)
        self.assertGreater(len(runs.runs), 0)
        self.assertEqual(ways, runs.runs)
        self.assertTrue(all(r.location.startswith("Letters.") for r in runs.runs), runs.runs)
        nobody = w.each_spurious_wakeup(said, package="Nobody")
        self.assertEqual([], nobody.runs)
        self.assertEqual("no thread waited in Nobody in Object.wait or LockSupport.park", nobody.unreached)

    def test_each_call_is_late_without_its_thread(self):
        start, _ = world("Letters")
        # Held with its thread, each letter still comes before the next: nothing differs.
        held = start.each_delayed_hit("Letters.send", lambda w: said(w)[0].split(",")[0])
        self.assertEqual(held.different, [])
        late = start.each_delayed_hit("Letters.send", lambda w: said(w)[0].split(",")[0], detach=True, return_value=True)
        self.assertEqual([(r.number, r.thread, r.outcome) for r in late.different],
                         [(1, "main", "sum 110"), (2, "main", "sum 101"), (3, "main", "sum 11")])

    def test_each_call_is_made_twice_in_a_run_of_its_own(self):
        start, _ = world("Letters")
        runs = start.each_repeated_call("Letters.read", lambda w: said(w)[0].split(",")[0], most=2)
        self.assertEqual([r.outcome for r in runs.different], ["sum 112", "sum 121"])
        self.assertTrue(runs.cut)
        self.assertIn("with one call repeated, 2 differ", str(runs))
        # What is said twice at the end changes nothing.
        self.assertEqual(start.each_repeated_call("Letters.title", said).different, [])


if __name__ == "__main__":
    unittest.main()

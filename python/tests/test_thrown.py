"""An exception that a script throws in a thread, and a run for each call of a method in which that one call throws."""
import unittest

from support import world

REFUSED = "java.util.concurrent.RejectedExecutionException"


def said(world):
    world.run()
    return world.machines[0].console.splitlines()


class Thrown(unittest.TestCase):
    def test_a_call_throws_and_does_nothing(self):
        w, jvm = world("Kitchen", arguments=["careful"])
        thread = w.run_to("Kitchen.cook")
        thread.throw_exception(REFUSED, "no thread left: 0/0")
        self.assertEqual(said(w), ["2 served, 1 refused, 0 waiting"])

    def test_what_nobody_catches_has_its_message_and_leaves(self):
        w, jvm = world("Kitchen")
        w.run_to("Kitchen.cook").throw_exception(REFUSED, "no thread left: 0/0")
        self.assertEqual(said(w), [f"{REFUSED}: no thread left: 0/0", "0 served, 1 refused, 2 waiting"])

    def test_an_exception_of_the_program_s_own(self):
        w, jvm = world("Kitchen", arguments=["careful"])
        w.run_to("Kitchen.cook").throw_exception("Kitchen$Refused", "burnt")
        self.assertEqual(said(w)[0], "Kitchen$Refused: burnt")

    def test_a_synchronized_method_gives_its_lock_back(self):
        w, jvm = world("Kitchen")
        w.run_to("Kitchen.washUp").throw_exception("java.lang.IllegalStateException")
        self.assertEqual(said(w), ["java.lang.IllegalStateException", "3 served, 0 refused, 0 waiting"])

    def test_the_history_goes_over_it_again(self):
        w, jvm = world("Kitchen")
        w.history = True
        w.run_to("Kitchen.cook").throw_exception(REFUSED, "no thread left")
        first = said(w)
        self.assertIsNotNone(w.reverse_continue("Kitchen.main"))
        self.assertEqual(w.machines[0].console, "")
        w.replay_continue()
        self.assertEqual(w.machines[0].console.splitlines(), first)

    def test_a_thread_that_waits_can_not_throw(self):
        w, jvm = world("Updates")
        a = jvm.begin("a")
        a.until("Updates.getApart")
        a.step(3)
        main = next(t for t in w.threads if t.name == "main")
        w.run(hold=[a])
        with self.assertRaisesRegex(ValueError, "cannot throw .* here: "):
            main.throw_exception(REFUSED)

    def test_what_is_no_exception_is_refused(self):
        w, _ = world("Kitchen")
        thread = w.run_to("Kitchen.cook")
        with self.assertRaisesRegex(ValueError, "cannot throw java.lang.String here"):
            thread.throw_exception("java.lang.String")

    def test_a_class_that_is_no_exception_ends_the_sweep(self):
        start, _ = world("Kitchen")
        with self.assertRaisesRegex(ValueError, "cannot throw java.lang.String here"):
            start.each_thrown_exception("Kitchen.cook", said, "java.lang.String")

    def test_each_call_fails_in_a_run_of_its_own(self):
        start, _ = world("Kitchen")
        failed = start.each_thrown_exception("Kitchen.cook", lambda w: said(w)[-1], REFUSED, "no thread left")
        self.assertEqual(failed.baseline, "3 served, 0 refused, 0 waiting")
        self.assertEqual([r.outcome for r in failed.different],
                         [f"{n} served, 1 refused, {2 - n} waiting" for n in range(3)])
        self.assertIn(f"3 runs with {REFUSED} thrown, one per run, 3 differ", str(failed))
        self.assertIn("hit 2, main at Kitchen.cook:", str(failed))
        # The careful one goes on with the rest.
        start, _ = world("Kitchen", arguments=["careful"])
        failed = start.each_thrown_exception("Kitchen.cook", lambda w: said(w)[-1], REFUSED)
        self.assertEqual({r.outcome for r in failed.runs}, {"2 served, 1 refused, 0 waiting"})


if __name__ == "__main__":
    unittest.main()

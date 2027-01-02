"""Runs and steps: where they stop, what they hold, copies and saved worlds, and what is refused."""
import tempfile
import unittest

from support import CLASSES, is_for_linux, said, world

import determino


class Run(unittest.TestCase):
    def test_a_program_runs_to_its_end(self):
        w, jvm = world("Given", arguments=["one", "two words"], options=["-Da.b=1"], processors=3)
        self.assertEqual(w.run().reason, "idle")
        self.assertEqual(jvm.status, 0)
        self.assertEqual(jvm.console.splitlines()[:2], ["[one, two words] String[]", "a.b=1"])
        self.assertEqual(jvm.threads, [])

    def test_a_world_at_rest_says_why(self):
        w, jvm = world("Embrace")
        self.assertEqual((w.stop_reason().kind, str(w.stop_reason())), ("goes", "a thread can continue"))
        self.assertEqual(w.run().reason, "idle")
        rest = w.stop_reason()
        left, right = jvm.thread("left-first"), jvm.thread("right-first")
        self.assertEqual((rest.kind, rest.threads, rest.steps, repr(rest)), ("deadlock", [left, right], [], "<rest deadlock>"))
        self.assertEqual(str(rest).splitlines()[0], 'deadlock: 0/0/1 "left-first", 0/0/2 "right-first" are waiting for each other')
        waits = {x.thread: x for x in w.thread_states()}
        self.assertEqual((waits[left].state, waits[left].owner, waits[right].owner), ("BLOCKED", right, left))
        self.assertRegex(waits[left].on, r"java.lang.Object@\d+")
        self.assertRegex(repr(waits[left]), r"<<thread 0/0/1 'left-first'> BLOCKED on java.lang.Object@\d+, held by <thread 0/0/2 'right-first'>>")
        self.assertEqual((left.pending_stores, left.can_go), (0, False))
        # One that is over, and one that only time moves.
        w, jvm = world("Hello")
        w.run()
        self.assertEqual((w.stop_reason().kind, w.thread_states()), ("over", []))
        w, jvm = world("Idles")
        w.run(hold=["time"])
        rest = w.stop_reason()
        self.assertEqual(rest.kind, "time")
        self.assertRegex(rest.steps[0], r"tick 0/\d+")
        self.assertIn("TIMED_WAITING", {x.state for x in w.thread_states()})

    def test_a_program_that_only_looks_round_now_and_then_rests(self):
        w, jvm = world("Idles")
        ended = w.run(until=determino.method("Idles$Work.does"))
        self.assertEqual((ended.thread, ended.thread.calls[0].method), (jvm.main, "does"))
        self.assertEqual(w.run(seconds=59).reason, "idle")
        self.assertEqual(jvm.static_field("Idles.rounds"), 0)
        self.assertEqual(w.run(seconds=121).reason, "idle")
        self.assertEqual(jvm.static_field("Idles.rounds"), 2)
        with self.assertRaisesRegex(determino.NotReached, "there are main, looks round"):
            jvm.begin("worker", max_steps=1_000_000)

    def test_a_run_goes_on_until_a_machine_says_something(self):
        w, a = world("Echo")
        b = w.java(CLASSES, "Echo")
        a.send_input("one\ntwo\n")
        b.send_input("two\n")
        ended = w.run(until=a.outputs("said two"))
        self.assertEqual((ended.thread.who, ended.point, said(a)), ((0, 0, 0), a.outputs("said two"), "you said one\nyou said two\n"))
        self.assertEqual(w.run().reason, "idle")
        self.assertEqual(said(b), "you said two\n")
        # What was said before doesn't count.
        self.assertEqual(w.run(until=determino.outputs("two")).reason, "idle")
        b.send_input("two\n")
        self.assertEqual(w.run(until=determino.outputs("two")).thread.who, (1, 0, 0))

    def test_a_program_asks_the_terminal_and_its_screen_can_be_read(self):
        w, a = world("CursorAsks")
        self.assertIsNone(a.screen)
        self.assertIsNone(a.cursor)
        if not is_for_linux():
            with self.assertRaisesRegex(ValueError, "only for Linux"):
                a.set_terminal(20, 6)
            return
        a.set_terminal(20, 6)
        w.run()
        self.assertEqual((a.screen, a.cursor), (["", "  [2;3R", "", "", "", ""], (2, 0)))
        self.assertIn("two\x1b[0m\x1b[6n [2;4R", said(a))

    def test_a_run_under_chaos_is_the_same_for_the_same_seed(self):
        ends = set()
        for seed in range(12):
            (one, a), (other, b) = world("Hasty"), world("Hasty")
            one.run(chaos=seed)
            other.run(chaos=seed)
            self.assertEqual((a.console, a.status), (b.console, b.status))
            ends.add(said(a))
        self.assertIn("one read: all of it\none park: true\ntwo threads: 100\n", ends)
        # How many seeds it takes to a third outcome differs from one JDK to another.
        for seed in range(12, 60):
            if len(ends) > 2:
                break
            w, m = world("Hasty")
            w.run(chaos=seed)
            ends.add(said(m))
        self.assertGreater(len(ends), 2)

    def test_a_policy_for_a_run_and_for_a_world(self):
        def says(own, **options):
            w, jvm = world("Turns")
            w.policy = own
            w.run(**options)
            return said(jvm)
        first = {"main": 9, "c": 2, "b": 1}
        by_priority = determino.Policy(quantum=50, priorities=first)
        self.assertEqual(says(by_priority), "cccbbbaaa")
        self.assertEqual(says("quantum=none"), "aaabbbccc")
        # The run's own goes before the world's.
        self.assertEqual(says("quantum=none", policy=by_priority), "cccbbbaaa")
        self.assertEqual(says(by_priority, policy=determino.Policy(quantum=None)), "aaabbbccc")
        self.assertEqual(says(by_priority, chaos=3), says(determino.Policy(), chaos=3))

    def test_a_world_is_saved_with_compiled_code_slow_links_and_thresholds(self):
        """Each of these is kept by two numbers, and JSON's keys are text: such a world could not be saved."""
        w = determino.World()
        a = w.java(CLASSES, "Loop")
        b = w.java(CLASSES, "Pools")
        w.set_latency(a, b, 0.25)
        w.set_bandwidth(b, a, 1000)
        w.run("Loop.mixed")
        a.compile("Loop.mixed")
        a.compile_c1("Loop.main")
        # It sets the thresholds of a pool.
        w.run(only=a.threads, max_steps=50_000)
        w.run(only=b.threads)
        with tempfile.TemporaryDirectory() as at:
            w.save(f"{at}/saved")
            again = determino.World.load(f"{at}/saved")
        self.assertTrue(again.state_equals(w))

    def test_a_run_has_no_step_limit_if_none_is_wanted(self):
        ended = [world("Turns")[0].run(max_steps=most) for most in (None, 1_000_000_000)]
        self.assertEqual(*[(e.reason, e.steps) for e in ended])
        jvm = world("Turns")[1]
        self.assertFalse(jvm.main.accesses(max_steps=None).reached)

    def test_a_policy_goes_with_its_world(self):
        w, _ = world("Turns")
        w.history = True
        w.policy = determino.Policy.chaos(7, threads="round-robin")
        before = w.copy()
        w.run(max_steps=100)
        w.policy = "network=delayed quantum=70"
        self.assertTrue(w.undo())
        self.assertTrue(w.state_equals(before))
        self.assertTrue(w.redo())
        self.assertEqual(w.policy, determino.Policy(quantum=70, network="delayed"))
        self.assertEqual(w.copy().policy, w.policy)
        with tempfile.TemporaryDirectory() as at:
            w.save(f"{at}/saved")
            self.assertEqual(determino.World.load(f"{at}/saved").policy, w.policy)
        plain = w.copy()
        plain.policy = ""
        self.assertTrue(plain.state_equals(w))

    def test_what_a_policy_says(self):
        p = determino.Policy
        self.assertEqual(str(p()), "")
        self.assertEqual(str(p(quantum=100, network="delayed", priorities={"my pool-*": 2})), "quantum=100 priority=my%20;pool-*:2 network=delayed")
        self.assertEqual(str(p.chaos(7, threads="round-robin", quantum=None)), "chaos=7 threads=round-robin quantum=none")
        self.assertEqual(p.parse("quantum=100 priority=my%20;pool-*:2"), p(quantum=100, priorities={"my pool-*": 2}))
        w, _ = world("Turns")
        for wrong, text in [(lambda: p(network="slow"), "network=slow: network is immediate, delayed or random"), (lambda: p(quantum=0), "a number of steps from 1, or none"),
                            (lambda: p.chaos(1, speed=3), "no policy is called speed: it is threads, "), (lambda: w.run(policy=p(), chaos=1), "specify either policy or chaos")]:
            with self.assertRaisesRegex(ValueError, text):
                wrong()

    def test_a_park_ends_for_no_reason(self):
        w, jvm = world("Hasty")
        main = jvm.main.until(determino.method("Hasty.main")).until(determino.method("LockSupport.park"))
        with self.assertRaisesRegex(determino.NotReached, "is not waiting"):
            main.spurious_wakeup()
        w.run(only=[main])
        main.spurious_wakeup()
        w.run(only=[main])
        self.assertIn("one park: false", said(jvm))

    def test_a_run_holds_threads_the_disk_the_network_and_time_and_nothing_else(self):
        w, _ = world("Buffers")
        with self.assertRaises(ValueError):
            w.run(hold=["disks"])

    def test_threads_are_taken_as_they_begin_and_run_to_their_end(self):
        w, jvm = world("Buffers")
        b, a = jvm.begin_all("Thread-1", "Thread-0")
        self.assertEqual([a.who, b.who], [(0, 0, 1), (0, 0, 2)])
        ended = w.run(until={b: determino.ENDS}, hold=[a])
        self.assertEqual((ended.thread.who, b.is_gone, a.is_gone, a.next_step), (b.who, True, False, "own "))
        with self.assertRaises(determino.NotReached):
            jvm.begin_all("Thread-7")
        with self.assertRaisesRegex(determino.NotReached, "limit after 10 steps"):
            world("Counter")[1].begin("Thread-0", max_steps=10)

    def test_of_several_threads_of_a_name_none_is_taken(self):
        w, jvm = world("OneName")
        w.run()
        with self.assertRaisesRegex(ValueError, "there are 2 threads named 'worker'"):
            jvm.thread("worker")
        self.assertEqual([t.name for t in jvm.threads], ["main", "worker", "worker"])

    def test_a_thread_that_has_not_begun_is_not_there(self):
        _, jvm = world("Buffers")
        with self.assertRaises(determino.NotReached):
            jvm.thread("Thread-0")
        begun = jvm.begin("Thread-0")
        self.assertEqual(jvm.thread("Thread-0"), begun)
        self.assertEqual(jvm.begin("Thread-0"), begun)  # It still stands at its beginning.
        begun.step()
        with self.assertRaisesRegex(determino.NotReached, "started earlier"):
            jvm.begin("Thread-0")

    def test_a_thread_that_waits_for_its_own_stores_says_so(self):
        w, jvm = world("OneName", memory="x86")
        with self.assertRaisesRegex(determino.NotReached, "waiting for its own stores"):
            jvm.main.step(100_000_000)

    def test_a_copy_goes_its_own_way_and_a_saved_world_is_the_same(self):
        w, jvm = world("Buffers")
        w.run(until="Buffers:16")
        other = w.copy()
        self.assertTrue(w.state_equals(other))
        w.run()
        self.assertFalse(w.state_equals(other))
        with tempfile.TemporaryDirectory() as directory:
            other.save(f"{directory}/world")
            again = determino.World.load(f"{directory}/world")
        self.assertTrue(again.state_equals(other))
        again.run()
        self.assertTrue(again.state_equals(w))

    def test_a_second_machine_draws_other_random_numbers(self):
        w = determino.World()
        first, second, third = [w.java(CLASSES, "Orders", seed=seed) for seed in (None, None, 1)]
        w.run()
        self.assertNotEqual(first.console, second.console)
        self.assertEqual(second.console.splitlines()[:3], third.console.splitlines()[:3])
        # On Windows SecureRandom mixes the machine's address and its time with what the system gives.
        if "\r\n" not in second.console:
            self.assertEqual(second.console, third.console)
        alone, jvm = world("Orders")
        alone.run()
        self.assertEqual(jvm.console, first.console)

    def test_each_component_shows_its_state(self):
        _, jvm = world("Buffers", memory="arm")
        for component in determino.COMPONENTS:
            self.assertIsInstance(jvm.look(component), str)

    def test_what_cannot_happen_is_an_error(self):
        w, jvm = world("Buffers")
        a = jvm.begin("Thread-0")
        with self.assertRaises(determino.NotReached):
            a.until("Buffers.main")
        with self.assertRaises(determino.NotReached):
            jvm.begin("nobody")
        for wrong in ["9/9/9", "nonsense"]:
            with self.assertRaises(ValueError):
                w.step(wrong)
        with self.assertRaises(ValueError):
            jvm.static_field("Buffers.none")
        with self.assertRaises(ValueError):
            w.run(until="load")

    def test_the_librarys_exceptions_have_a_base_class_and_the_one_they_had(self):
        _, jvm = world("Buffers")
        with self.assertRaises(determino.DeterminoError):
            jvm.thread("nobody")
        with self.assertRaises(determino.DeterminoError) as raised:
            determino._determino.lines_of(b"not a class file")
        self.assertEqual(type(raised.exception), determino.NotModelled)
        self.assertIsInstance(raised.exception, RuntimeError)

    def test_a_script_goes_back_and_on(self):
        w, jvm = world("Buffers")
        self.assertRaises(ValueError, w.reverse_continue, "store Buffers.x")
        w.history = True
        w.run()
        end = w.copy()
        writer = w.reverse_continue("store Buffers.x")
        self.assertEqual((writer.name, jvm.static_field("Buffers.x")), ("Thread-0", 0))
        self.assertIsNone(w.reverse_continue("store Buffers.x"))
        self.assertEqual(w.replay_continue("store Buffers.rb").name, "Thread-1")
        self.assertIsNone(w.replay_continue("store Buffers.rb"))
        self.assertTrue(w.state_equals(end))
        w.reverse_steps(10)
        w.replay_steps(4)
        self.assertFalse(w.state_equals(end))
        w.replay_steps(100)
        self.assertTrue(w.state_equals(end))
        self.assertTrue(w.undo() and not w.undo() and w.redo())
        self.assertTrue(w.state_equals(end))

    def test_a_thread_goes_on_through_what_was_gone_back_over(self):
        w, jvm = world("Buffers")
        w.history = True
        main = w.run(until="Buffers.main:17").thread
        w.run()
        end = w.copy()
        w.reverse_continue("Buffers.main:17")
        w.reverse_continue("Buffers.main:16")
        self.assertEqual(main.replay_next_line().calls[0].line, 17)
        # It waits for the first thread there: what that one did is done on the way.
        self.assertEqual(main.replay_next_line().calls[0].line, 18)
        self.assertEqual(jvm.static_field("Buffers.x"), 1)
        here = w.copy()
        self.assertFalse(main.replay_step()._world.state_equals(here))
        with self.assertRaises(determino.NotReached):
            while True:
                main.replay_next_line()
        self.assertTrue(w.state_equals(end))
        self.assertEqual(jvm.console, end.machines[0].console)


if __name__ == "__main__":
    unittest.main()

"""How a run ended: which threads took its steps, how far time went, and the words for where everything stands."""
import pathlib
import unittest

from support import world

import determino

DEBUGGED = pathlib.Path(__file__).resolve().parents[2] / "tests" / "guests" / "debugged"


class Ends(unittest.TestCase):
    def test_a_run_that_a_timer_keeps_alive_says_which_thread_took_the_steps_and_how_far_time_went(self):
        w, jvm = world("Sweeps")
        sweeper = jvm.begin("sweeper")
        ended = w.run(max_steps=20_000)
        self.assertEqual(ended.reason, "limit")
        busiest, steps = ended.steps_by_thread[0]
        self.assertEqual((busiest.name, busiest.who), ("sweeper", sweeper.who))
        self.assertGreater(steps, ended.steps // 2)
        # Half a minute for each time round, and each takes some tens of steps.
        self.assertGreater(ended.seconds, 3600)
        self.assertRegex(repr(ended), r"^<limit after \d+ steps: \d+% sweeper.*; [\d.e+]+ s of the world's time>$")
        # With time held the same run rests, and nothing is said of where steps went.
        rests = w.run(hold=["time"], max_steps=20_000)
        self.assertEqual((rests.reason, rests.seconds), ("rests", 0.0))
        self.assertRegex(repr(rests), r"^<rests after \d+ steps>$")

    def test_time_goes_by_as_far_as_it_is_told_to(self):
        w, jvm = world("Sweeps")
        jvm.begin("sweeper")
        w.run(hold=["time"])
        swept = lambda: jvm.static_field("Sweeps.sweeps")
        self.assertEqual(swept(), 0)
        # The sleep of half a minute doesn't end within twenty seconds, and does within the next twenty.
        self.assertEqual(w.pass_time(20).seconds, 20)
        self.assertEqual(swept(), 0)
        self.assertEqual(w.pass_time(20).seconds, 20)
        self.assertEqual(swept(), 1)
        self.assertGreaterEqual(w.pass_time(65).seconds, 65)
        self.assertEqual(swept(), 3)

    def test_threads_are_held_by_name_or_pattern_and_a_run_goes_past_where_it_stands(self):
        w = determino.World()
        jvm = w.java(str(DEBUGGED / "files"), "shop.Till")
        main = jvm.threads[0]
        other = jvm.begin("other")
        self.assertTrue(main.inside("Till.main") and main.inside("shop.Till.main") and not main.inside("Till.pay"))
        # Held by a pattern, the other thread stays where it began while main ends.
        w.run(hold=["oth*"])
        self.assertEqual([t.name for t in w.threads if t.can_go], ["other"])
        self.assertIn("other: can go", w.where())
        self.assertRegex(w.where(), r"(?m)^main: waiting.*; in shop\.Till\.main:37$")
        with self.assertRaisesRegex(ValueError, r"nobody: expected a thread, .* or the name of a live thread \(.*other.*\)"):
            w.run(hold=["nobody"])
        # It stands at the entry of its method: a run to that point ends at once, and with `again` at the next call of it.
        w.run(until="Till.pay", only=[other])
        self.assertTrue(other.inside("Till.pay:14"), w.where())
        self.assertEqual(w.run(until={other: "Till.pay"}).steps, 0)
        self.assertEqual(w.run(until={other: "Till.pay"}, again=True).reason, "rests")


if __name__ == "__main__":
    unittest.main()

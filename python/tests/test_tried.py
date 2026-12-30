"""Each other order of the two accesses of a race or a possible lost update, and what the program came to."""
import unittest

from support import world


def said(world):
    world.run()
    return world.machines[0].console.split()


def watched(start):
    """The races and lost updates of a plain run, by the field."""
    copy = start.copy()
    copy.detect_races()
    copy.run()
    return {r.name: r for r in copy.races() + copy.lost_updates()}


class TriedRaces(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.start, _ = world("Tills")
        cls.found = watched(cls.start)

    def test_a_lost_update_does_harm(self):
        tried = self.start.try_race(self.found["Tills.left"], said)
        self.assertEqual(tried.baseline, ["4", "8"])
        self.assertEqual({r.outcome[-1] for r in tried.runs}, {"9"})
        self.assertEqual(len(tried.different), 2)
        self.assertIn("held between its load at Tills.left:", str(tried))

    def test_a_race_that_the_run_had_in_the_good_order_is_turned_round(self):
        tried = self.start.try_race(self.found["Tills.name"], said)
        self.assertEqual({tuple(r.outcome) for r in tried.different}, {("no", "name", "8")})

    def test_a_race_that_does_no_harm_differs_in_no_run(self):
        tried = self.start.try_race(self.found["Tills.statistics"], said)
        self.assertEqual((len(tried.runs), tried.different), (3, []))
        self.assertTrue(all(r.unreached is None for r in tried.runs))

    def test_the_world_itself_stays_where_it_was(self):
        self.start.try_race(self.found["Tills.name"], said)
        self.assertEqual(self.start.machines[0].console, "")

    def test_a_world_that_is_past_the_access_says_so(self):
        late = self.start.copy()
        late.run()
        tried = late.try_race(self.found["Tills.name"], said)
        self.assertEqual(tried.different, [])
        self.assertIn("take a copy before the run that you watch", tried.runs[0].unreached)

    def test_a_race_of_another_schedule_says_so(self):
        copy = self.start.copy()
        copy.detect_races()
        ann = copy.run_to("Tills.setLeft:16")
        copy.run(hold=[ann])
        copy.run()
        race = next(r for r in copy.races() if r.name == "Tills.name")
        self.assertIn("wasn't a plain `run()`", self.start.try_race(race, said).runs[0].unreached)

    def test_an_outcome_that_throws_is_an_outcome(self):
        def whole(world):
            assert said(world)[-1] == "8", "a sale is lost"
        tried = self.start.try_race(self.found["Tills.left"], whole)
        self.assertEqual({r.outcome for r in tried.different}, {"AssertionError: a sale is lost"})

    def test_each_kind_of_lock_and_a_volatile_field(self):
        start, _ = world("Updates")

        def value(world):
            world.run()
            return world.machines[0].processes[0].static_field(name)
        for name, update in watched(start).items():
            field = name.removeprefix("Updates.")
            if field in ("apart", "apartInLock", "volatiles"):
                tried = start.try_race(update, value)
                self.assertEqual((tried.baseline, [r.outcome for r in tried.runs]), (2, [1, 1]), name)

    def test_a_program_with_a_timer_that_never_ends_is_held_all_the_same(self):
        start, _ = world("TillWithTimer")

        def left(world):
            world.run(seconds=5)
            return world.machines[0].processes[0].static_field("TillWithTimer.left")
        copy = start.copy()
        copy.detect_races()
        copy.run(seconds=5)
        update = next(u for u in copy.lost_updates() if u.name == "TillWithTimer.left")
        tried = start.try_race(update, left)
        self.assertEqual((tried.baseline, [r.outcome for r in tried.runs]), (8, [9, 9]))


if __name__ == "__main__":
    unittest.main()

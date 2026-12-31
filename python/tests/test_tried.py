"""Each other order of the two accesses of a race or a possible lost update, and what the program came to."""
import unittest
import unittest.mock

import determino
import support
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

    def test_a_directed_run_that_recorded_its_history_is_tried_from_its_end(self):
        ran = self.start.copy()
        ran.detect_races()
        ran.history = True
        ann = ran.run_to("Tills.setLeft:16")
        ran.run(hold=[ann])
        ran.run()
        printed = ran.machines[0].console
        tried = ran.try_race(next(r for r in ran.races() if r.name == "Tills.name"), said)
        self.assertEqual(tried.baseline[:2], ["no", "name"])
        self.assertIn("4", {r.outcome[0] for r in tried.different})
        self.assertEqual(ran.machines[0].console, printed)

    def test_it_goes_back_once_for_each_access(self):
        # In a long history that takes longer than all else.
        ran, _ = world("Fenced", memory="arm")
        ran.history = True
        ran.detect_races(package="Fenced")
        ran.run()
        race = next(r for r in ran.races() if r.name.endswith(".size"))
        with unittest.mock.patch("determino._tried._to_the_access", side_effect=determino._tried._to_the_access) as goes_back:
            self.assertGreaterEqual(len(ran.try_race(race, said).runs), 4)
        self.assertEqual(goes_back.call_count, 2)

    def test_the_copies_do_not_look_for_races(self):
        # It takes several times the time, and gigabytes for a large program.
        ran = self.start.copy()
        ran.history = True
        ran.detect_races()
        ran.run()

        def looks(world):
            world.run()
            return len(world.races())
        tried = ran.try_race(next(r for r in ran.races() if r.name == "Tills.name"), looks)
        self.assertEqual({tried.baseline, *(r.outcome for r in tried.runs if not r.unreached)}, {0})
        self.assertTrue(ran.races())

    def test_an_access_before_the_history_began_says_so(self):
        ran = self.start.copy()
        ran.detect_races()
        ran.run()
        ran.history = True
        race = next(r for r in ran.races() if r.name == "Tills.name")
        self.assertIn("before world.history was turned on", ran.try_race(race, said).runs[0].unreached)

    def test_an_outcome_that_throws_is_an_outcome(self):
        def whole(world):
            assert said(world)[-1] == "8", "a sale is lost"
        tried = self.start.try_race(self.found["Tills.left"], whole)
        self.assertEqual({r.outcome for r in tried.different}, {"AssertionError: a sale is lost"})

    def tried_on(self, field, program="Shares", **machine):
        start, _ = world(program, **machine)
        race = next(r for name, r in watched(start).items() if name.startswith(program) and name.endswith(field))
        return {r.place.split(" at ")[0]: r.outcome for r in start.try_race(race, lambda w: " ".join(said(w))).runs}

    def test_arm_can_show_an_object_before_its_constructor_is_done(self):
        for memory in ("arm", "power"):
            self.assertIn("box 0,", self.tried_on(".size", memory=memory)["defers its store"])
        self.assertNotIn("defers its store", self.tried_on(".size", memory="x86"))

    def test_the_thread_whose_store_is_late_stops_before_a_lock_forces_it_out(self):
        # A plain run lets the writer have its lock while the reader sleeps.
        self.assertEqual(self.tried_on(".size", program="Announces", memory="arm")["defers its store"], "box 0")

    def test_what_forces_a_late_store_out_is_named(self):
        watched, _ = world("Fenced", memory="arm")
        watched.history = True
        watched.detect_races(package="Fenced")
        watched.run(hold=["looks*"])
        watched.run()
        # The lock doesn't order the threads, as only one of them takes it.
        race = next(r for r in watched.races() if r.name.endswith(".size"))
        run = next(r for r in watched.try_race(race, said).runs if r.place.startswith("defers"))
        self.assertRegex(run.unreached, r"^the processor does the store at the latest before .* at Fenced\.fill:\d+, and until then looks ")

    def test_a_load_gives_an_older_value(self):
        for memory, printed in (("arm", {"value 0"}), ("power", {"value 0"}), ("x86", set())):
            ran, _ = world("Stale", memory=memory)
            ran.history = True
            ran.detect_races(package="Stale")
            ran.run(hold=["looks*"])
            ran.run()
            race = next(r for r in ran.races() if r.name == "Stale.value")
            older = [r for r in ran.try_race(race, said).runs if "stale value" in r.place]
            self.assertEqual({" ".join(r.outcome) for r in older}, printed, memory)

    def test_what_keeps_a_load_from_an_older_value_is_named(self):
        ran, _ = world("Stale", memory="arm", arguments=["fence"])
        ran.history = True
        ran.detect_races(package="Stale")
        ran.run(hold=["looks*"])
        ran.run()
        race = next(r for r in ran.races() if r.name == "Stale.value")
        older = next(r for r in ran.try_race(race, said).runs if "stale value" in r.place)
        self.assertRegex(older.unreached, r"observed a newer value before its loadfence at .* from Stale\.")

    @unittest.skipUnless(support.is_for_linux(), "32 bits need a JDK for Linux")
    def test_a_long_is_torn_on_32_bits(self):
        for memory in ("plain", "x86", "arm"):
            tried = self.tried_on(".wide", memory=memory, bits=32)
            self.assertIn("wide 4294967295", tried["between the two halves of its store"], memory)
        self.assertNotIn("between the two halves of its store", self.tried_on(".wide"))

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

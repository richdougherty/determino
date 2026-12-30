"""Data races of a run, and a run that has to reach its point."""

import unittest

from support import CLASSES

import determino


class Races(unittest.TestCase):
    def test_races_are_found_and_what_is_ordered_is_none(self):
        w = determino.World()
        w.java(CLASSES, "Races")
        plain = w.copy()
        w.detect_races()
        ended = w.run()
        self.assertEqual(ended.reason, "rests")
        places = {race.name for race in w.races()}
        # Locks, a latch, `start`, `join`, volatile fields and a concurrent map order the others.
        self.assertEqual([p for p in places if p.startswith("Races.")], ["Races.plain"])
        race = next(race for race in w.races() if race.name == "Races.plain")
        self.assertEqual({race.first.name, race.second.name}, {"main", "other"})
        self.assertEqual({race.first.op, race.second.op}, {"load", "store"})
        self.assertRegex(str(race), r"^Races\.plain: ")
        # The list isn't safe for threads, and its races are told by where the program calls it.
        listed = [race for race in w.races() if "ArrayList" in race.first.location]
        self.assertTrue(listed)
        self.assertTrue(all("from Races." in race.first.location for race in listed), listed)
        # The same steps as without it.
        self.assertEqual((plain.run().steps, plain.races()), (ended.steps, []))
        w.detect_races(False)
        self.assertEqual(w.races(), [])

    def test_a_race_is_found_though_the_accesses_are_far_apart_in_the_run(self):
        w = determino.World()
        main = w.java(CLASSES, "Races").threads[0]
        w.detect_races()
        other = main.process.begin("other")
        w.run(hold=[main])
        w.run(hold=[other])
        self.assertIn("Races.plain", {race.name for race in w.races()})

    def test_a_run_to_a_point_that_no_thread_reaches_is_an_error(self):
        w = determino.World()
        w.java(CLASSES, "Races")
        self.assertIn(w.run_to("Races.both").name, ("main", "other"))
        with self.assertRaisesRegex(determino.NotReached, r"Races has no method bot: did you mean both\?"):
            w.run_to("Races.bot")


if __name__ == "__main__":
    unittest.main()

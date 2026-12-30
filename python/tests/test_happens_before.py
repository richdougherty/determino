"""What orders two accesses of a run (`World.happens_before`)."""
import itertools
import unittest

from support import CLASSES

import determino


class HappensBefore(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.world = determino.World()
        cls.world.history = True
        cls.world.java(CLASSES, "Races")
        cls.world.run()

    def first_and_last(self, field):
        """The first store of a field, and its last access by another thread."""
        log = [e.access for e in self.world.access_log(field)]
        store = next(a for a in log if a.op == "store" and a.name in ("main", "other"))
        return store, [a for a in log if a.thread != store.thread][-1]

    def test_a_volatile_store_and_its_load_order_two_threads(self):
        order = self.world.happens_before(*self.first_and_last("Races.beforeReady"))
        self.assertTrue(order)
        self.assertEqual([(s.name, s.event.split()[0]) for s in order.steps], [("main", "store"), ("other", "load")])
        self.assertTrue(all("Races.ready" in s.event for s in order.steps), str(order))
        self.assertRegex(str(order), r"(?s)^\d+  main  store  at Races.main:\d+\n  \d+  main  store Races.ready.*\n\d+  other  load  at Races")

    def test_a_monitor_and_the_start_of_a_thread(self):
        order = self.world.happens_before(*self.first_and_last("Races.locked"))
        self.assertEqual([s.event.split(" java")[0] for s in order.steps][-2:], ["unlock", "try lock"], str(order))
        order = self.world.happens_before(*self.first_and_last("Races.beforeStart"))
        self.assertEqual([(s.name, s.event.split()[0]) for s in order.steps], [("main", "start")], str(order))

    def test_nothing_orders_a_race(self):
        order = self.world.happens_before(*self.first_and_last("Races.plain"))
        self.assertIsNone(order)

    def test_it_agrees_with_the_list_of_races(self):
        watched = determino.World()
        watched.java(CLASSES, "Races")
        watched.detect_races()
        watched.run()
        racing = {r.name for r in watched.races()}
        for field in ("plain", "locked", "guarded", "beforeReady", "beforeEnd", "counted"):
            log = [e.access for e in self.world.access_log(f"Races.{field}")]
            pairs = [(a, b) for a, b in itertools.combinations(log, 2) if a.thread != b.thread and "store" in (a.op, b.op)]
            self.assertTrue(pairs)
            self.assertEqual(any(not self.world.happens_before(a, b) for a, b in pairs), f"Races.{field}" in racing, field)

    def test_the_two_can_be_given_in_either_order_and_be_of_one_thread(self):
        first, second = self.first_and_last("Races.beforeReady")
        self.assertEqual(self.world.happens_before(second, first).first, first)
        log = [e.access for e in self.world.access_log("Races.plain") if e.access.name == "main"]
        own = self.world.happens_before(log[0], log[-1]._replace(step=log[-1].step))
        self.assertEqual(own.steps, [])

    def test_an_access_of_another_world_is_refused(self):
        first, second = self.first_and_last("Races.plain")
        with self.assertRaisesRegex(ValueError, "did not make the two accesses"):
            self.world.happens_before(first._replace(thread=(0, 0, 77)), second)


if __name__ == "__main__":
    unittest.main()

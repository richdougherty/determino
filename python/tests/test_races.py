"""Data races of a run, and a run that has to reach its point."""

import pathlib
import tempfile
import unittest
import zipfile

import support
from support import CLASSES

import determino


class Races(unittest.TestCase):
    @unittest.skipUnless(support.is_for_linux(), "32 bits need a JDK for Linux")
    def test_a_race_on_a_long_is_found_on_32_bits_too(self):
        found = {}
        for bits in (64, 32):
            w = determino.World()
            w.history = True
            w.java(CLASSES, "Shares", bits=bits)
            w.detect_races(package="Shares")
            w.run()
            # An object is at another address on 32 bits.
            found[bits] = {race.name.split("@")[0] for race in w.races() if race.name.startswith("Shares")}
            self.assertTrue(all("Shares." in e.access.location for e in w.access_log("Shares.wide")), bits)
        self.assertIn("Shares.wide", found[64])
        self.assertEqual(found[32], found[64])

    def test_pairs_that_only_the_order_of_a_lock_put_in_order_are_found_if_asked_for(self):
        found = {}
        for package in ((), "ThroughLocks"):
            w = determino.World()
            w.java(CLASSES, "ThroughLocks")
            w.detect_races(package=package, include_potential=True)
            # The first thread does all it has to do before the second begins.
            w.run(hold=["second*"])
            self.assertEqual(w.run().reason, "idle")
            self.assertEqual([r for r in w.races() if r.name.startswith("ThroughLocks.")], [])
            found[package] = {race.name.removeprefix("ThroughLocks.") for race in w.potential_races("ThroughLocks")}
        # Neither a flag, a queue, a latch, `wait` and `notify`, nor a thread's start and end is left to chance.
        self.assertEqual(found[()], {"byChance", "byChanceOfReentrant", "halfGuarded"})
        self.assertEqual(found["ThroughLocks"], found[()])

    def test_a_final_field_races_if_the_object_was_out_before_its_constructor_was_over(self):
        def races(constructor):
            w = determino.World()
            w.java(CLASSES, "Escapes")
            w.detect_races(package="Escapes")
            w.run(until="Escapes.pause", when=lambda t: str(t.calls[1].class_name).replace("/", ".") == constructor, hold=["reader*"])
            w.run(hold=["main"])
            self.assertEqual(w.run().reason, "idle")
            found = [r for r in w.races() if r.name.endswith(".limit")]
            return w.machines[0].console.splitlines(), [(r.name.split("@")[0], r.first.op, r.second.op) for r in found]

        # Read before it was stored, and read after that but still within the constructor. `Done` is out by a race too, but whole.
        self.assertEqual(races("Escapes$Early"), (["0 - 7"], [("Escapes$Early", "load", "store")]))
        self.assertEqual(races("Escapes$Late"), (["7 7 7"], [("Escapes$Late", "store", "load")]))

    def test_calls_that_must_take_turns_race_though_every_field_is_volatile(self):
        def calls(*exclusive, on=True):
            w = determino.World()
            w.java(CLASSES, "OneConsumer")
            w.detect_races(on, package="OneConsumer", exclusive_calls=exclusive)
            self.assertEqual(w.run().reason, "idle")
            return w, [r for r in w.races() if r.first.op == "call"]

        # The two in turns, and those with a lock, synchronized or the caller's, are ordered. The method is the interface's.
        w, found = calls("OneConsumer.Takes.poll")
        race, = found
        self.assertRegex(race.name, r"^OneConsumer\$Named@\d+\.poll\(\)$")
        self.assertEqual({race.first.name, race.second.name}, {"one", "two"})
        self.assertRegex(str(race.second), r"^call by \w+ at OneConsumer\.lambda\$takes\$0:42, step \d+$")
        self.assertEqual([r for r in w.races() if "Ring" in r.name], [])
        with self.assertRaisesRegex(ValueError, "takes accesses, not calls"):
            w.happens_before(race.first, race.second)
        with self.assertRaisesRegex(ValueError, r"world.each_delayed_hit with a line within OneConsumer\$Named$"):
            w.try_race(race, lambda w: None)
        # A static method, on its own, and a class for all its methods.
        self.assertEqual([r.name for r in calls("OneConsumer.next")[1]], ["OneConsumer.next()"])
        self.assertEqual([r.name.split("@")[0] for r in calls("Ring")[1]], ["OneConsumer$Named"])
        # `offer` and `poll` by the same threads: only as a group do the calls of the two exclude one another.
        self.assertEqual(len(calls(("Ring.offer", "Ring.poll"))[1]), 1)
        self.assertEqual(calls()[1], [])
        # A name that nothing has is said at the end of the run.
        w = determino.World()
        w.java(CLASSES, "OneConsumer")
        w.detect_races(exclusive_calls=["Ring.pol", ("Locked.offer", "OneConsumer.Takes")])
        self.assertEqual(w.run().diagnostics, ["Ring has no method pol: did you mean poll?"])

    def test_races_are_found_and_what_is_ordered_is_none(self):
        w = determino.World()
        w.java(CLASSES, "Races")
        plain = w.copy()
        w.detect_races()
        ended = w.run()
        self.assertEqual(ended.reason, "idle")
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

    def test_only_the_accesses_of_a_package_or_class_are_noted(self):
        def names(**options):
            w = determino.World()
            w.java(CLASSES, "Races")
            w.detect_races(**options)
            w.run()
            return {race.name.split("@")[0] for race in w.races()}
        all_of_them = names()
        self.assertEqual(names(package="Races"), all_of_them)
        self.assertEqual({n for n in names(package="java.util.ArrayList") if not n.startswith("java.util.")}, set())
        self.assertIn("Races.plain", all_of_them)
        self.assertEqual(names(package=["org.example", "Race"]), set())

    def test_a_race_is_found_though_the_accesses_are_far_apart_in_the_run(self):
        w = determino.World()
        main = w.java(CLASSES, "Races").threads[0]
        w.detect_races()
        other = main.process.begin("other")
        w.run(hold=[main])
        w.run(hold=[other])
        self.assertIn("Races.plain", {race.name for race in w.races()})

    def test_what_the_jvm_links_between_two_stores_orders_nothing(self):
        # From a jar, the JDK's own loader and linker run, and both threads use their tables.
        with tempfile.TemporaryDirectory() as files:
            with zipfile.ZipFile(f"{files}/links.jar", "w") as jar:
                for file in pathlib.Path(CLASSES).glob("LinksBetween*.class"):
                    jar.write(file, file.name)
            w = determino.World()
            w.java(files, "LinksBetween", class_path="links.jar")
            w.detect_races()
            w.run()
        race, = [race for race in w.races() if race.name.startswith("LinksBetween")]
        self.assertEqual((race.first.name, race.second.name), ("first", "second"))

    def test_a_package_is_told_of_races_in_the_jdk_s_parser(self):
        w = determino.World()
        w.java(CLASSES, "SharedParser")
        w.detect_races(package="SharedParser")
        w.run()
        found = [race for race in w.races() if "xerces" in race.first.location]
        self.assertTrue(found)
        self.assertTrue(all("from SharedParser.parse" in race.first.location for race in found), found)

    def test_updates_that_can_be_lost_are_listed_and_what_is_kept_is_not(self):
        w = determino.World()
        w.java(CLASSES, "Updates")
        w.detect_races()
        w.run()
        found = {u.name.split("@")[0]: u for u in w.lost_updates()}
        # Updates$Handed isn't among them: nobody else had it before its constructor was over.
        names = ["Updates$Early", "Updates.apart", "Updates.apartInLock", "Updates.volatiles", "java.util.concurrent.atomic.AtomicInteger"]
        self.assertEqual(sorted(k for k in found), names, "\n".join(map(str, found.values())))
        update = found["Updates.apart"]
        self.assertEqual((update.load.op, update.store.op, update.other.op), ("load", "store", "store"))
        self.assertEqual(update.load.thread, update.store.thread)
        self.assertNotEqual(update.load.thread, update.other.thread)
        self.assertRegex(str(update), r"^Updates.apart: load by .* at Updates.getApart:\d+, .* in between: store by ")
        # None of them is a race.
        self.assertEqual(w.races(), [])
        # As it says: with one thread held before the store, the update of the other one is lost.
        w = determino.World()
        main = w.java(CLASSES, "Updates").threads[0]
        a, _ = main.process.begin_all("a", "b")
        a.until("Updates.setApart")
        w.run(hold=[a])
        w.run()
        self.assertEqual(main.process.static_field("Updates.apart"), 1)

    def test_a_run_to_a_point_that_no_thread_reaches_is_an_error(self):
        w = determino.World()
        w.java(CLASSES, "Races")
        self.assertIn(w.run_to("Races.both").name, ("main", "other"))
        with self.assertRaisesRegex(determino.NotReached, r"Races has no method bot: did you mean both\?"):
            w.run_to("Races.bot")

    def test_readers_of_a_shared_lock_are_not_ordered_by_it(self):
        w = determino.World()
        w.java(CLASSES, "SharedReads")
        w.detect_races()
        self.assertEqual(w.run().reason, "idle")
        names = {race.name for race in w.races()}
        # `get` of a map in the order of use changes it, and so does `hits++`, both under a lock for reading.
        self.assertIn("SharedReads.hits", names)
        self.assertTrue([n for n in names if "LinkedHashMap" in n], names)
        # What writers change and readers only read is in order.
        self.assertNotIn("SharedReads.version", names)


if __name__ == "__main__":
    unittest.main()

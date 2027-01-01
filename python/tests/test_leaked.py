"""Threads that nothing can wake any more, what is never closed, and locks in opposite orders."""

import re
import unittest

from support import CLASSES, is_for_windows

import determino


class Leaked(unittest.TestCase):
    def test_a_thread_is_leaked_while_no_other_thread_can_reach_what_it_waits_for(self):
        world = determino.World()
        world.java(CLASSES, "Forgotten")
        self.assertEqual(world.leaked_threads(), [])
        ended = world.run()
        self.assertEqual(ended.reason, "idle")
        # `takes` waits at a queue in a static field; `main` waits for `asks`, which nobody can wake; the pool was dropped.
        names = {thread.name for thread in world.leaked_threads()}
        self.assertEqual(names, {"main", "asks", "pool-1-thread-1"})
        self.assertIn("asks is leaked: waiting on java.util.concurrent.CompletableFuture$Signaller@", str(ended))
        self.assertIn("\"asks\" is leaked: java.util.concurrent.CompletableFuture$Signaller@",
                      str(world.stop_reason()))

    def test_a_program_that_ended_or_deadlocks_has_none(self):
        for main in ("Races", "Embrace"):
            world = determino.World()
            world.java(CLASSES, main)
            world.run()
            self.assertEqual(world.leaked_threads(), [], main)

    def test_what_a_program_can_no_longer_close_is_listed_with_who_opened_it(self):
        world = determino.World()
        world.history = True
        world.java(CLASSES, "LeftOpen", arguments=["leaks"])
        world.run(until="LeftOpen.leakyAsk")
        self.assertRegex("\n".join(map(str, world.leaked_files())), r"^file /app/empty, opened by main at LeftOpen\.leaky:30, step \d+$")
        world.run()
        found = world.leaked_files()
        self.assertEqual([(f.kind, re.sub(r"(127.0.0.1:)\d+ ->", r"\1PORT ->", f.name), f.opened.location, f.has_ended) for f in found], [
            ("file", "/app/empty", "LeftOpen.leaky:30", True),
            ("socket", "127.0.0.1:PORT -> 127.0.0.1:7000", "LeftOpen.leakyAsk:47", True)])
        self.assertEqual((found[0].stack[0], found[0].stack[-1]), ("java.io.FileInputStream.open0", "LeftOpen.main:21"))
        self.assertIn("/app/log", [f.name for f in world.leaked_files(include_reachable=True)])
        # The JDK keeps a socket of its own open, except on Windows.
        self.assertEqual(any(f.is_jdk for f in world.leaked_files(include_reachable=True, include_jdk=True)), not is_for_windows())
        analysis = world.analyze(leaked_files=True)
        analysis.advance()
        self.assertEqual(analysis.world.leaked_files(), found)

    def test_what_is_closed_is_not_listed(self):
        world = determino.World()
        with self.assertRaises(ValueError):
            world.leaked_files()
        world.history = True
        world.java(CLASSES, "LeftOpen", arguments=["closes"])
        world.run()
        self.assertEqual(world.leaked_files(), [])

    def test_calls_without_the_other_are_listed(self):
        world = determino.World()
        world.history = True
        world.java(CLASSES, "Lending")
        world.run()
        kept, twice = world.unpaired_calls("Lending$Shelf.borrow", "Lending$Shelf.giveBack")
        self.assertRegex(str(kept), r"^Lending\$Book@\d+ is not released: acquired by reader at Lending\.forgets:31, step \d+$")
        self.assertRegex(str(twice), r"^\S+ is released by main at Lending\.returnsTwice:42, step \d+: already released by main at \S+:41, ")
        with self.assertRaises(determino.DeterminoError):
            world.unpaired_calls("Lending$Shelf.lend", "Lending$Shelf.giveBack")

    def test_a_notification_before_the_wait_is_listed(self):
        for how, op, by in (("monitor", "notify", "ringer"), ("condition", "signal", "signaller")):
            world = determino.World()
            world.history = True
            world.java(CLASSES, "EarlyNotify", arguments=[how])
            ended = world.run()
            [missed] = world.missed_notifications()
            self.assertEqual((missed.thread.name, missed.notification.op, missed.notification.name), ("main", op, by))
            self.assertRegex(str(missed), r"^main is waiting on \S+ at EarlyNotify\.\w+:\d+, last (notified|signalled) by " + by)
            self.assertEqual("while no thread was waiting" in str(ended), how == "monitor")
            analysis = world.analyze(missed_notifications=True)
            analysis.advance()
            self.assertEqual(analysis.world.missed_notifications()[0].notification, missed.notification)

    @unittest.skipIf(is_for_windows(), "the program syncs a directory, which Windows refuses to open")
    def test_output_before_the_file_is_durable_is_listed(self):
        def ran(how):
            world = determino.World()
            world.history = True
            world.java(CLASSES, "SaysSaved", arguments=[how], disk="ext4")
            world.run()
            return world

        world = ran("unsynced")
        [early] = world.unsynced_outputs()
        self.assertEqual((early.path, early.write.op, early.destination, early.times), ("/app/orders", "write", "console", 2))
        self.assertRegex(str(early), r"^main writes to console at SaysSaved\.main:31 \(2 times\), step \d+, while its write of /app/orders at ")
        analysis = world.analyze(unsynced_outputs=True)
        analysis.advance()
        self.assertEqual(analysis.world.unsynced_outputs(), [early])
        self.assertEqual(ran("synced").unsynced_outputs(), [])

    def test_locks_in_opposite_orders_are_listed_though_the_run_ends(self):
        def ran(how):
            world = determino.World()
            world.history = True
            world.java(CLASSES, "LockOrder", arguments=[how])
            self.assertEqual(world.run().reason, "idle")
            return world
        for how in ("monitors", "locks"):
            world = ran(how)
            [inversion] = world.lock_order_inversions()
            one, two = inversion.acquisitions
            self.assertEqual((one.held.lock, one.acquired.lock), (two.acquired.lock, two.held.lock))
            self.assertEqual((one.held.access.name, two.held.access.name, inversion.guard, inversion.times), ("one", "two", None, 1))
            self.assertRegex(str(inversion), r"^lock order inversion, potential deadlock: one acquires \S+ at LockOrder\.\w+:\d+ while holding ")
            analysis = world.analyze(lock_order_inversions=True)
            analysis.advance()
            self.assertEqual(analysis.world.lock_order_inversions(), [inversion])
        for how in ("tried", "joined", "same"):
            self.assertEqual(ran(how).lock_order_inversions(include_guarded=True), [], how)
        world = ran("guarded")
        self.assertEqual(world.lock_order_inversions(), [])
        [inversion] = world.lock_order_inversions(include_guarded=True)
        self.assertRegex(str(inversion), r"^lock order inversion, guarded by java\.lang\.Object@\d+: ")


if __name__ == "__main__":
    unittest.main()

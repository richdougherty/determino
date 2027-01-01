"""Threads that nothing can wake any more."""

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
        self.assertRegex("\n".join(map(str, world.leaked_files())), r"^file /empty, opened by main at LeftOpen\.leaky:30, step \d+$")
        world.run()
        found = world.leaked_files()
        self.assertEqual([(f.kind, re.sub(r"(127.0.0.1:)\d+ ->", r"\1PORT ->", f.name), f.opened.location, f.has_ended) for f in found], [
            ("file", "/empty", "LeftOpen.leaky:30", True),
            ("socket", "127.0.0.1:PORT -> 127.0.0.1:7000", "LeftOpen.leakyAsk:47", True)])
        self.assertEqual((found[0].stack[0], found[0].stack[-1]), ("java.io.FileInputStream.open0", "LeftOpen.main:21"))
        self.assertIn("/log", [f.name for f in world.leaked_files(include_reachable=True)])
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


if __name__ == "__main__":
    unittest.main()

"""Threads that nothing can wake any more."""

import unittest

from support import CLASSES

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


if __name__ == "__main__":
    unittest.main()

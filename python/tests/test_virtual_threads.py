"""The virtual threads of a JVM."""
import unittest

from support import determino, said, world


class VirtualThreads(unittest.TestCase):
    def test_they_are_listed_with_their_states_and_calls_also_without_a_carrier(self):
        w, machine = world("Virtuals")
        w.run(until="outputs ends TERMINATED")
        parks, sleeps, enters, awaits = machine.virtual_threads
        self.assertEqual([(t.name, t.state) for t in (parks, sleeps, enters, awaits)],
                         [("parks", "WAITING"), ("sleeps", "TIMED_WAITING"), ("enters", "BLOCKED"), ("awaits", "WAITING")])
        self.assertEqual(determino.class_name(parks.object), "java.lang.VirtualThread")
        self.assertIsNone(parks.carrier)
        self.assertRegex(repr(parks), r"^<virtual thread parks: WAITING for java\.util\.concurrent\.CountDownLatch\$Sync@\w+>$")
        # JDK 21 keeps the carrier of one that waits for a monitor.
        self.assertIn(enters.carrier, [None, *machine.threads])
        call = next(c for c in parks.calls if (c.class_name, c.method) == ("Virtuals", "await"))
        self.assertIsNotNone(call.line)
        with self.assertRaisesRegex(ValueError, "virtual thread's call"):
            call.change("how", None)
        w.run()
        self.assertEqual(said(machine).splitlines()[-1], "ends TERMINATED")
        self.assertEqual(machine.virtual_threads, [])


if __name__ == "__main__":
    unittest.main()

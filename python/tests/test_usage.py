"""Monitors, heap and clocks as data."""
import unittest

import support


class UsageTest(unittest.TestCase):
    def test_a_monitor_names_its_owner_and_who_is_blocked_or_waits(self):
        world, machine = support.world("MonitorUse")
        world.run(hold="time")
        entered, waited = sorted((m for m in world.monitors() if m.object.startswith("java.lang.Object@")), key=lambda m: m.owner is None)
        names = [[t.name for t in all] for all in (entered.blocked, entered.waiting, waited.blocked, waited.waiting)]
        self.assertEqual((entered.owner, entered.entry_count, names), (machine.main, 2, [["enters"], [], [], ["waiter"]]))
        self.assertEqual((entered.process, entered.virtual_owner, waited.owner, waited.entry_count), (machine.processes[0], None, None, 0))
        self.assertIn("(entry count 2); blocked: ", str(entered))
        self.assertIn(": not owned; waiting: ", str(waited))
        world.run()
        self.assertEqual((support.said(machine), world.monitors()), ("interrupted\n", []))

    def test_the_heap_and_the_clocks(self):
        world, machine = support.world("MonitorUse")
        before = machine.clock
        world.run(hold="time")
        heap = machine.heap_usage
        self.assertEqual((heap.allocation_stats["java.lang.Object"][0] >= 2, heap.limit), (True, None))
        self.assertTrue(0 < heap.used <= heap.peak)
        machine.tick(2)
        after = machine.clock
        self.assertGreaterEqual(after.monotonic - before.monotonic, 2)
        self.assertGreaterEqual(after.wall_clock - before.wall_clock, 2)
        self.assertEqual(after.monotonic, machine.monotonic_time)
        self.assertGreater(after.cycles, before.cycles)
        self.assertEqual(machine.disk_latency, 0)
        machine.set_disk_latency(0.25)
        self.assertEqual(machine.disk_latency, 0.25)
        with self.assertRaisesRegex(ValueError, "has no JVM"):
            machine.scripted_process("peer").heap_usage


if __name__ == "__main__":
    unittest.main()

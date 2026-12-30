"""Monitors, heap and clocks as data."""
import traceback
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
        machine.advance_time(2)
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

    def test_a_methods_instructions_are_points(self):
        world, machine = support.world("Buffers")
        machine.main.until("Buffers.main")
        all = machine.disassemble("Buffers.main")
        self.assertEqual([i.code_index for i in all], list(range(len(all))))
        self.assertEqual((all[0].bytecode_index, all[0].line, all[-1].line), (0, 7, 20))
        last = next(i for i in all if i.line == 17)
        machine.main.until(f"Buffers.main@{last.bytecode_index}")
        self.assertEqual((machine.main.calls[0].line, machine.main.calls[0].bytecode), (17, last.bytecode_index))

    def test_a_number_is_no_name_of_a_new_machine(self):
        world, _ = support.world("MonitorUse")
        for number in 0, 1:
            with self.assertRaisesRegex(TypeError, rf"takes its name; machines\[{number}\] is one that exists"):
                world.machine(number)
        self.assertEqual(len(world.machines), 1)

    def test_an_old_name_is_answered_with_the_new_one(self):
        world, machine = support.world("Buffers")
        for of, old, new in ((world, "same_as", "state_equals"), (machine, "settle", "flush_stores"), (machine.main, "alone", "run_alone"),
                             (machine.views, "on_its_way", None), (world, "alone", None)):
            with self.assertRaises(AttributeError) as raised:
                getattr(of, old)
            self.assertEqual("it is named" in str(raised.exception), new is not None)
            self.assertIn(f"'{new}'" if new else old, str(raised.exception))
        self.assertFalse(hasattr(world, "settle"))

    def test_a_wrong_name_is_answered_with_a_public_one(self):
        world, _ = support.world("Buffers")
        for wrong, suggested in (("histroy", "history"), ("require_history", "history"), ("zzzz", None)):
            with self.assertRaises(AttributeError) as raised:
                getattr(world, wrong)
            shown = traceback.format_exception(raised.exception)[-1]
            self.assertEqual(shown.count("Did you mean"), 1 if suggested else 0, shown)
            self.assertIn(f"Did you mean: '{suggested}'?" if suggested else wrong, shown)


if __name__ == "__main__":
    unittest.main()

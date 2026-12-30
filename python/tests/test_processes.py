"""Several processes on a machine, some of them scripted."""
import unittest

from support import CLASSES, is_for_windows, said, world

import determino


class Processes(unittest.TestCase):
    def test_each_process_has_threads_and_statics_of_its_own(self):
        w, m = world("Buffers", memory="x86")
        other = m.java("Buffers", start=False)
        a = other.begin("Thread-0", hold=[m.main])
        self.assertEqual(a.who[:2], (0, 1))
        a.until("load Buffers.y")
        self.assertEqual((other.static_field("Buffers.x"), len({t.process for t in m.threads})), (0, 2))
        self.assertEqual(a.calls[0].method, "lambda$main$0")
        w.run()
        self.assertEqual([p.status for p in m.processes], [0, 0])

    def test_a_lock_of_a_process_that_is_killed_goes_to_the_next(self):
        w = determino.World()
        disk = "C:\\" if is_for_windows() else "/tmp"
        m = w.java(CLASSES, "Takes", arguments=[disk, "one", "waits"])
        w.run(hold=["time"])  # of two that start together either may be the first at the lock
        two = m.java("Takes", arguments=[disk, "two"])
        self.assertEqual(m.processes, [two.machine.processes[0], two])
        self.assertEqual((two.main.who, two.main.process, two.main.name), ((0, 1, 0), two, "main"))
        one = m.processes[0]
        w.run(hold=["time"])
        self.assertEqual((one.output, two.output, two.status), (m.console, "", None))
        as_it_was = w.copy()
        one.kill()
        w.run()
        self.assertIn(one.status, (137, 1))
        self.assertEqual((one.threads, two.status, said(m)), ([], 0, "one has turn 1\ntwo has turn 2\ntwo is done\n"))
        with self.assertRaises(ValueError):
            one.kill()
        # In the world as it was, the first lets go by itself.
        as_it_was.run()
        self.assertEqual([p.status for p in as_it_was.machines[0].processes], [0, 0])
        m.fail_power()
        self.assertEqual(len(m.processes), 1)
        with self.assertRaises(ValueError):
            two.status

    def test_a_script_plays_a_process_that_holds_a_lock(self):
        w = determino.World()
        disk = "C:\\" if is_for_windows() else "/tmp/"
        m = w.java(CLASSES, "Takes", arguments=[disk, "one"])
        backup = m.scripted_process("backup", arguments=["--all"])
        with self.assertRaises(FileNotFoundError):
            backup.open(disk + "turns")
        turns = backup.open(disk + "turns", "w+")
        self.assertEqual((turns.write(b"\0\0\0\x29"), turns.size(), turns.read(3, at=1)), (4, 4, b"\0\0\x29"))
        self.assertTrue(turns.lock(100, 1))
        w.run(hold=["time"])
        self.assertEqual((m.console, m.processes), ("", [m.processes[0], backup]))
        turns.unlock(100, 1)  # the same bytes: Windows wants that
        m.main.until(determino.text("write"))
        # The JVM has it now. In a copy the process waits, and gets it once the JVM is done.
        self.assertFalse(turns.lock(100, 1, wait=False))
        as_it_was = w.copy()
        with self.assertRaises(determino.NotReached):
            turns.lock(100, 1)
        self.assertTrue(w.state_equals(as_it_was))
        turns.lock(100, 1, now=False)
        copy = w.copy()
        for each in w, copy:
            scripted = each.machines[0].processes[1]
            with self.assertRaises(determino.NotReached):
                scripted.answer()
            each.run()
            self.assertIs(scripted.answer(), True)
            self.assertEqual(scripted.file(3), determino.File(scripted, 3))
            scripted.print("saved\n")
            scripted.exit(2)
            self.assertEqual((scripted.status, scripted.output, said(each.machines[0])),
                             (2, "saved\n", "one has turn 42\none is done\nsaved\n"))
            with self.assertRaises(ValueError):
                scripted.list(disk)
        self.assertTrue(w.state_equals(copy))

    def test_a_script_plays_what_a_program_starts_and_asks_that_to_end(self):
        is_windows = is_for_windows()
        w = determino.World()
        m = w.java(CLASSES, "Consults", arguments=["oracle", "-v"], environment={"NAME": "value", "PATH": "C:\\opt" if is_windows else "/opt"})
        m.register_program("C:\\opt\\oracle.exe" if is_windows else "/opt/oracle")
        w.run(hold=["time"])
        oracle = m.processes[-1]
        self.assertEqual((oracle.command, oracle.number), (["oracle", "-v"], 1))
        self.assertEqual((oracle.directory, oracle.environment["NAME"]), (m.processes[0].directory, "value"))
        self.assertEqual(oracle.environment, m.processes[0].environment)
        self.assertEqual((oracle.file(0).read(100), oracle.file(0).read(100)), (b"question\n", b""))
        oracle.file(1).write("answer\n")
        oracle.file(2).write("doubt\n")
        oracle.exit(3)
        w.run(until=m.outputs("waits"))
        self.assertEqual(said(m), "answer and doubt, 3, value\nwaits\n")
        # Its hooks run, or they don't.
        killed = w.copy().machines[0].processes[0]
        killed.kill()
        self.assertEqual((killed.status, "hook" in killed.output), (1 if is_windows else 137, False))
        if is_windows:
            with self.assertRaises(ValueError):
                m.processes[0].terminate()
            return
        m.processes[0].terminate()
        self.assertIsNone(m.status)
        w.run(hold=["time"])
        self.assertEqual((m.status, m.console.splitlines()[-1]), (143, "hook"))


if __name__ == "__main__":
    unittest.main()

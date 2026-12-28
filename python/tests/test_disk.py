"""Files, full disks, and power cuts."""
import unittest

from support import world

import determino


class Disk(unittest.TestCase):
    def test_a_full_disk_takes_a_part_of_a_write_and_then_nothing(self):
        w, jvm = world("Full", arguments=["/tmp"])
        jvm.limit_disk_space(1)
        w.run()
        said = jvm.console.splitlines()
        if "linux-listener-end" in jvm.quirks:
            self.assertEqual(said[:2], ["a: 4096", "b in part: java.io.IOException: No space left on device"])
        else:  # JAVA_HOME's JDK is one for macOS or Windows, which write all or nothing.
            self.assertRegex(said[0], "^a: java.io.IOException: (No space left on device|There is not enough space on the disk)$")
        jvm.limit_disk_space(None)
        with self.assertRaises(ValueError):
            w.step("room 1/1")  # There is no such machine.

    def test_a_thread_stays_in_the_middle_of_a_write(self):
        w, jvm = world("Midway", arguments=["over"])
        writer, reader = jvm.begin_all("Thread-0", "Thread-1")
        while not writer.next_step.startswith("write fd"):
            writer.step()
        with self.assertRaises(determino.NotReached):
            writer.partly(12)  # That is all of it.
        if "linux-listener-end" not in jvm.quirks:  # JAVA_HOME's JDK is one for macOS or Windows.
            with self.assertRaises(determino.NotReached):
                writer.partly(5)
            return
        writer.partly(5)
        reader.alone()
        w.run()
        self.assertEqual(jvm.console, "wrote 12 | bbbbbaaaaaaa | bbbbbbbbbbbb\n")

    def test_the_disk_tells_all_that_a_power_cut_can_leave(self):
        for main, states in [("Careful", {b"old", b"new"}), ("Careless", {b"old", b"new", bytes(3)})]:
            w, jvm = world(main, disk="ext4")
            jvm.put("/data/state", b"old")
            while own := [s for s in w.possible_steps() if s.startswith(("send ", "page ", "commit "))]:
                w.step(own[0])
            self.assertEqual(w.run(hold=["disk"]).reason, "rests")
            found = jvm.after_power_cuts("/data")
            self.assertEqual({files["/data/state"] for files in found}, states)
            if main == "Careless":
                self.assertEqual(found[0], {"/data/state": b"old"})
                with self.assertRaises(ValueError):
                    jvm.after_power_cuts("/data", max_states=2)
            self.assertEqual(jvm.file("/data/state"), b"new")

    def test_after_a_power_cut_the_machine_goes_on_with_any_of_what_the_disk_may_have_kept(self):
        for disk in "ext4", "btrfs", "apfs":
            w, jvm = world("Careless", disk=disk)
            jvm.put("/data/state", b"old")
            w.run(hold=["disk"])
            jvm.tick(1000)
            before = jvm.look("clock")
            for files in jvm.after_power_cuts("/data"):
                again = w.copy()
                machine, = again.machines
                machine.fail_power("/data", files)
                self.assertEqual({p: machine.file(p) for p in machine.files if p.startswith("/data/")}, files)
                self.assertEqual(machine.after_power_cuts("/data"), [files])
                self.assertIsNone(machine.status)
                again.run()
                self.assertEqual((machine.status, machine.file("/data/state")), (0, b"new"), before)

    def test_what_a_power_cut_left_can_be_put_on_another_machine(self):
        left = {"/data/empty": None, "/data/log": b"abc", "/data/logs/1": b""}
        _, jvm = world("Buffers", disk="ext4")
        for path, contents in left.items():
            jvm.put(path, contents)
        self.assertEqual(jvm.after_power_cuts("/data"), [{**left, "/data/logs": None}])
        with self.assertRaises(ValueError):
            jvm.put("/data/log", None)

    def test_a_disk_nobody_knows_is_refused(self):
        with self.assertRaises(ValueError):
            world("Buffers", disk="ntfs")


if __name__ == "__main__":
    unittest.main()

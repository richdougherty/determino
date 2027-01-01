"""Files, full disks, and power cuts."""
import unittest

from support import CLASSES, is_for_windows, said, temporary_directory, world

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
            w.step("disk-space 1/1")  # There is no such machine.

    def test_a_process_can_have_so_many_files_open_and_no_more(self):
        w, jvm = world("OpenLimit", arguments=["full"])
        jvm.limit_open_files(64)
        w.run()
        self.assertIn("room for 0\n  FileInputStream: java.io.FileNotFoundException: ", jvm.console.replace("\r\n", "\n"))
        self.assertIn("at most 64 file descriptors", jvm.look("os"))
        jvm.limit_open_files(None)
        self.assertNotIn("file descriptors per process", jvm.look("os"))

    def test_a_slow_drive_keeps_who_makes_a_file_safe_and_who_waits_for_that(self):
        for seconds, lines in ((0, "order 1\norder 2\n"), (0.05, "order 1\norder 2\n"), (0.5, "order 1\n")):
            w, jvm = world("Journal")
            jvm.set_disk_latency(seconds)
            start = jvm.clock.monotonic
            w.run()
            self.assertEqual(jvm.read_file("/tmp/journal").decode(), lines)
            self.assertEqual("order 2 is lost: the journal is busy\n" * (seconds == 0.5), said(jvm))
            count = len(lines.splitlines())
            self.assertTrue(count * seconds <= jvm.clock.monotonic - start < count * seconds + 1, (jvm.clock.monotonic - start, seconds))
        self.assertIn("disk latency 500 ms", jvm.look("os"))
        with self.assertRaises(ValueError):
            jvm.set_disk_latency(-1)
        # What it writes isn't safe before the call is over.
        w, jvm = world("Journal", disk="ext4")
        jvm.set_disk_latency(0.5)
        writer = w.run(until=determino.text("sync fd")).thread
        writer.step()
        self.assertFalse(writer.can_go)
        jvm.fail_power()
        self.assertFalse(jvm.read_file("/tmp/journal"))

    def test_a_small_force_waits_for_a_large_one_that_the_drive_got_before(self):
        for disk, limit, large, small in (("ext4", None, 0, 0), ("ext4", 1 << 20, 10, 10), ("ext4", 1 << 19, 20, 20),
                                          ("btrfs", 1 << 20, 10, 10), (None, 1 << 20, 0, 0)):
            w, jvm = world("SharedDrive", disk=disk)
            jvm.limit_disk_bandwidth(limit)
            self.assertEqual(jvm.disk_bandwidth, limit)
            log = w.run(until=determino.begins("log")).thread
            first = w.run(until=determino.text("sync fd"), hold=[log]).thread
            first.step()
            self.assertEqual(first.can_go, not large, disk)
            w.run()
            self.assertEqual(sorted(said(jvm).splitlines()), [f"/tmp/checkpoint {large} tenths", f"/tmp/log {small} tenths"])
        self.assertIn("disk bandwidth 1048576 bytes/s", jvm.look("os"))
        with self.assertRaises(ValueError):
            jvm.limit_disk_bandwidth(0)
        # With both, each call has the latency too. The step says it in bytes, and the power's failure leaves the limit.
        w, jvm = world("SharedDrive", disk="ext4")
        jvm.set_disk_latency(0.5)
        w.step("disk-bandwidth 0/1048576")
        w.run()
        self.assertIn("/tmp/checkpoint 15 tenths", said(jvm))
        jvm.fail_power()
        self.assertEqual((jvm.disk_bandwidth, jvm.disk_latency), (1 << 20, 0.5))

    def test_the_files_say_what_a_power_failure_would_leave(self):
        w, jvm = world("Journal", disk="ext4")
        writer = w.run(until=determino.text("sync fd")).thread
        journal = next(f for f in jvm.list_files(temporary_directory()) if f.path == temporary_directory() + "/journal")
        self.assertEqual((journal.type, journal.links, journal.size, journal.dirty_pages), ("file", 1, 8, {0: "dirty"}))
        self.assertFalse(journal.is_durable)
        self.assertIn("8 bytes, 1 page dirty, not on disk", str(journal))
        after = w.copy()
        after.machines[0].fail_power()
        left = {f.path: f.size for f in after.machines[0].list_files(temporary_directory())}
        self.assertEqual(left, {f.path: f.durable_size for f in jvm.list_files(temporary_directory()) if f.durable_size is not None})
        writer.step()
        journal = next(f for f in jvm.list_files(temporary_directory()) if f.path == temporary_directory() + "/journal")
        self.assertEqual((journal.dirty_pages, journal.is_durable, journal.durable_size), ({}, True, 8))
        self.assertEqual([f.path for f in jvm.list_files(temporary_directory() + "/journal")], [temporary_directory() + "/journal"])

    @unittest.skipIf(is_for_windows(), "its files have no numbers of users")
    def test_a_file_s_new_owner_is_listed_and_lost_in_a_power_failure_until_it_is_synced(self):
        w = determino.World()
        jvm = w.java(CLASSES, "GivesAway", arguments=["/data/a"], user=0, disk="ext4")
        jvm.write_file("/data/a", b"text")

        def owner():
            a, = jvm.list_files("/data/a")
            return a.user, a.group, a.is_durable

        self.assertEqual(owner(), (0, 0, True))
        w.run(until=determino.text("sync fd"))
        self.assertEqual(owner(), (7, 8, False))
        self.assertIn("contents, mode, or owner not durable (4 bytes on disk)", str(jvm.list_files("/data/a")[0]))
        after = w.copy()
        after.machines[0].fail_power()
        lost, = after.machines[0].list_files("/data/a")
        self.assertEqual((lost.user, lost.group), (0, 0))
        w.run()
        self.assertEqual(owner(), (7, 8, True))

    def test_one_system_call_takes_as_long_as_a_script_says(self):
        w, jvm = world("Journal")
        w.history = True
        writer = w.run(until=determino.text("sync fd")).thread
        writer.delay(0.5)
        w.run()
        self.assertEqual("order 2 is lost: the journal is busy\n", said(jvm))
        self.assertIn("500000000", next(s for s in w.script() if s.startswith("delay ")))
        w, jvm = world("Journal")
        writer = w.run(until=determino.text("sync fd")).thread
        writer.delay(3600)
        writer.delay(0)
        w.run()
        self.assertEqual(jvm.read_file("/tmp/journal"), b"order 1\norder 2\n")
        w, jvm = world("Hello")
        w.run(until="Hello.main")
        with self.assertRaisesRegex(determino.NotReached, "is not at a system call"):
            jvm.main.delay(1)
        with self.assertRaises(ValueError):
            jvm.main.delay(-1)

    def test_a_bit_flips_on_the_drive_and_stays_so_after_a_power_cut(self):
        for disk in (None, "ext4"):
            w, jvm = world("Hello", disk=disk)
            w.history = True
            jvm.write_file("/data", b"abc")
            jvm.flip_bit("/data", 1)
            self.assertEqual(jvm.read_file("/data"), b"acc")
            jvm.flip_bit("/data", 2, bit=7)
            self.assertEqual(w.script()[-1][:4], "rot ")
            jvm.fail_power()
            self.assertEqual(jvm.read_file("/data"), b"ac\xe3")
            for wrong in (("/data", 3), ("/data", 0, 8), ("/", 0), ("/nothing", 0)):
                with self.assertRaises(ValueError):
                    jvm.flip_bit(*wrong)
        w, jvm = world("Hello", disk="btrfs")
        jvm.write_file("/data", b"abc")
        with self.assertRaisesRegex(ValueError, "cannot flip bit"):
            jvm.flip_bit("/data", 1)

    def test_what_is_written_and_not_safe_yet_is_listed_with_its_steps(self):
        w, jvm = world("Careless", disk="ext4")
        jvm.write_file("/data/state", b"old")
        self.assertEqual(jvm.look("writes"), "everything written is on disk\n")
        w.run(hold=["disk"])
        waits = jvm.look("writes").splitlines()
        self.assertRegex(waits[0], r"^/data/state: page 0 is being written to disk  \(step page 0/\d+/0\)$")
        self.assertEqual(waits[-1], "metadata changes (names, sizes, permissions) pending commit  (step commit 0)")
        # A page that waits isn't on the drive yet as programs read it.
        with self.assertRaisesRegex(ValueError, "cannot flip bit"):
            jvm.flip_bit("/data/state", 0)
        w.step(waits[0].split("(step ")[1].rstrip(")"))
        self.assertEqual(len(jvm.look("writes").splitlines()), len(waits) - 1)
        jvm.flip_bit("/data/state", 0)
        w, jvm = world("Hello")
        self.assertEqual(jvm.look("writes"), "every write is on disk at once: this disk has no file system's rules\n")

    def test_a_thread_stays_in_the_middle_of_a_write(self):
        w, jvm = world("Midway", arguments=["over"])
        writer, reader = jvm.begin_all("Thread-0", "Thread-1")
        while not writer.next_step.startswith("write fd"):
            writer.step()
        with self.assertRaises(determino.NotReached):
            writer.step_io(12)  # That is all of it.
        if "linux-listener-end" not in jvm.quirks:  # JAVA_HOME's JDK is one for macOS or Windows.
            with self.assertRaises(determino.NotReached):
                writer.step_io(5)
            return
        writer.step_io(5)
        reader.run_alone()
        w.run()
        self.assertEqual(jvm.console, "wrote 12 | bbbbbaaaaaaa | bbbbbbbbbbbb\n")

    def test_the_disk_tells_all_that_a_power_cut_can_leave(self):
        for main, states in [("Careful", {b"old", b"new"}), ("Careless", {b"old", b"new", bytes(3)})]:
            w, jvm = world(main, disk="ext4")
            jvm.write_file("/data/state", b"old")
            while own := [s for s in w.possible_steps() if s.startswith(("send ", "page ", "commit "))]:
                w.step(own[0])
            self.assertEqual(w.run(hold=["disk"]).reason, "idle")
            found = jvm.after_power_cuts("/data")
            self.assertEqual({files["/data/state"] for files in found}, states)
            if main == "Careless":
                self.assertEqual(found[0], {"/data/state": b"old"})
                with self.assertRaises(ValueError):
                    jvm.after_power_cuts("/data", max_states=2)
            some = jvm.after_power_cuts("/data", representative=True)
            self.assertEqual((some[0], {files["/data/state"] for files in some}), (found[0], states))
            self.assertEqual(jvm.read_file("/data/state"), b"new")

    def test_after_a_power_cut_the_machine_goes_on_with_any_of_what_the_disk_may_have_kept(self):
        for disk in "ext4", "btrfs", "apfs":
            w, jvm = world("Careless", disk=disk)
            jvm.write_file("/data/state", b"old")
            w.run(hold=["disk"])
            jvm.advance_clock(1000)
            before = jvm.look("clock")
            for files in jvm.after_power_cuts("/data"):
                again = w.copy()
                machine, = again.machines
                machine.fail_power("/data", files)
                self.assertEqual({p: machine.read_file(p) for p in machine.files if p.startswith("/data/")}, files)
                self.assertEqual(machine.after_power_cuts("/data"), [files])
                self.assertIsNone(machine.status)
                again.run()
                self.assertEqual((machine.status, machine.read_file("/data/state")), (0, b"new"), before)

    def test_what_a_power_cut_left_can_be_put_on_another_machine(self):
        left = {"/data/empty": None, "/data/log": b"abc", "/data/logs/1": b""}
        _, jvm = world("Buffers", disk="ext4")
        for path, contents in left.items():
            jvm.write_file(path, contents)
        self.assertEqual(jvm.after_power_cuts("/data"), [{**left, "/data/logs": None}])
        with self.assertRaises(ValueError):
            jvm.write_file("/data/log", None)

    def test_a_disk_nobody_knows_is_refused(self):
        with self.assertRaises(ValueError):
            world("Buffers", disk="ntfs")


if __name__ == "__main__":
    unittest.main()

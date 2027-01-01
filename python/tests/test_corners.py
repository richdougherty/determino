"""Corners of the JVM and of the systems that programs seldom come to. What the guest `Corners` prints is what a real JVM does."""
import errno
import pathlib
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest

from support import CLASSES, is_for_windows, said, world

import determino


def corner(*arguments, turn=10_000, **options):
    w, jvm = world("Corners", arguments=list(arguments), **options)
    ended = w.run(max_steps=20_000_000, policy=determino.Policy(quantum=turn))
    assert ended.reason == "idle", ended
    return said(jvm)


def class_file(name, above="java/lang/Object", major=65):
    """An empty public class."""
    def text(s):
        return b"\x01" + struct.pack(">H", len(s)) + s.encode()
    constants = text(name) + b"\x07\x00\x01" + text(above) + b"\x07\x00\x03"
    return struct.pack(">IHHH", 0xCAFEBABE, 0, major, 5) + constants + struct.pack(">7H", 0x21, 2, 4, 0, 0, 0, 0)


class Jvm(unittest.TestCase):
    def test_a_records_last_component_is_compared_first_and_its_name_may_have_a_dollar(self):
        self.assertEqual(corner("record"), "equals b\nequals a\ntrue\nWith$Dollar[i=1]\n")

    def test_an_array_made_by_reflection_can_be_too_large(self):
        self.assertEqual(corner("too large", heap=1 << 26), "Java heap space\n")

    def test_a_weak_reference_that_a_soft_one_keeps_is_cleared(self):
        self.assertEqual(corner("soft"), "null\n")

    def test_a_stream_tells_and_skips_more_than_an_int_can_say(self):
        self.assertEqual(corner("far"), "2147483647 3000000000 2000000000 -1\n")

    @unittest.skipUnless(sys.platform == "linux", "peak memory is read from /proc")
    def test_a_long_empty_file_takes_no_memory(self):
        # The peak since its program began: `getrusage` has that of the process it was forked from in it.
        script = (
            "import sys; sys.path.insert(0, 'tests'); from test_corners import corner; corner('far');"
            "print(next(line.split()[1] for line in open('/proc/self/status') if line.startswith('VmHWM')))"
        )
        at = pathlib.Path(__file__).parent.parent
        said = subprocess.run([sys.executable, "-c", script], check=True, cwd=at, capture_output=True, text=True)
        self.assertLess(int(said.stdout.split()[-1]), 1 << 20)

    def test_a_constant_that_names_itself_is_a_format_error(self):
        self.assertEqual(corner("names itself"), "ClassFormatError\n")

    def test_setting_the_time_of_access_alone_leaves_that_of_the_last_change(self):
        self.assertEqual(corner("times"), "true\n")

    def test_who_waited_for_a_class_to_be_initialized_holds_no_monitor_afterwards(self):
        for turn in 1, 3, 7:
            self.assertEqual(corner("initialize", turn=turn), "0\n0\n", turn)

    def load(self, name, **files):
        with tempfile.TemporaryDirectory() as directory:
            for c in pathlib.Path(CLASSES).glob("Corners*.class"):
                shutil.copy(c, directory)
            for file, content in files.items():
                (pathlib.Path(directory) / f"{file}.class").write_bytes(content)
            w = determino.World()
            jvm = w.java(directory, "Corners", arguments=["load", name])
            self.assertEqual(w.run(max_steps=20_000_000).reason, "idle")
            return said(jvm)

    def test_a_class_file_in_the_wrong_place_is_refused(self):
        self.assertEqual(self.load("A", A=class_file("p/A")), "java.lang.NoClassDefFoundError: A (wrong name: p/A)\n")

    def test_classes_above_each_other_are_refused(self):
        self.assertEqual(self.load("B", A=class_file("A", "B"), B=class_file("B", "A")), "java.lang.ClassCircularityError: B\n")

    def test_a_class_of_a_newer_java_is_refused(self):
        self.assertEqual(self.load("A", A=class_file("A")), "class A\n")
        said = self.load("A", A=class_file("A", major=99))
        self.assertTrue(said.startswith("java.lang.UnsupportedClassVersionError: A has been compiled by a more recent version"), said)
        self.assertIn("(class file version 99.0), this version of the Java Runtime only recognizes class file versions up to ", said)


class Memory(unittest.TestCase):
    def test_compiled_code_keeps_the_lock_of_an_object_that_a_static_field_holds(self):
        w, jvm = world("Published")
        w.run(until=jvm.outputs("compile it"))
        jvm.compile("Published.both")
        a, b = jvm.begin_all("Thread-0", "Thread-1")
        a.until("store Published.x").step()
        w.run(hold=[a], max_steps=100_000)
        w.run()
        self.assertEqual(said(jvm).splitlines()[-1], "true")

    def test_one_thing_to_hold_needs_no_list_around_its_name(self):
        w, jvm = world("Published")
        self.assertEqual(w.run(hold="time", max_steps=1000).steps, 1000)
        self.assertEqual(w.run(hold=jvm.main, max_steps=1000).steps, 0)
        with self.assertRaisesRegex(ValueError, "^nobody: expected a thread"):
            w.run(hold="nobody")
        for only in ("main", "ma*"):
            self.assertEqual(w.copy().run(only=only, max_steps=1000).steps, 1000)
        with self.assertRaisesRegex(ValueError, "only='nobody': expected a live thread"):
            w.run(only="nobody")

    def copies(self, memory, *arguments):
        w, jvm = world("Copied", memory=memory, arguments=list(arguments))
        jvm.intrinsic("java.lang.System.arraycopy", steps="whole")
        return w, jvm, *jvm.begin_all("Thread-0", "Thread-1")

    def test_a_whole_copy_is_not_torn_within_an_element(self):
        for memory in "views", "arm", "power":
            w, jvm, a, b = self.copies(memory, "first")
            w.run(only=[a])
            while "[0]" not in b.next_step:
                b.step()
            me, found = f"{b.who[0]}/{b.who[1]}/{b.who[2]}", set()
            for step in [s for s in w.possible_steps() if s == me or s.startswith(f"older {me}/")]:
                c = w.copy()
                c.step(step)
                c.run()
                found.add(said(c.machines[0]).strip())
            self.assertIn("ffffffff", found, memory)
            self.assertGreater(len(found), 1, memory)
            self.assertLessEqual(found, {"0", "1010101", "ffffffff"}, memory)

    def test_a_store_on_its_way_does_not_come_back_over_a_copy(self):
        w, jvm, a, b = self.copies("power")
        while "[0]" not in b.next_step:
            b.step()
        b.step()
        w.run(only=[a])
        w.run()
        self.assertEqual(said(jvm), "-1\n")


class Files(unittest.TestCase):
    def setUp(self):
        self.world = determino.World()
        self.machine = self.world.toy("exit\n")
        self.one, self.two = self.machine.scripted_process("one"), self.machine.scripted_process("two")

    def refused(self, error, act, *arguments, **options):
        with self.assertRaises(OSError) as e:
            act(*arguments, **options)
        self.assertEqual(errno.errorcode[e.exception.errno], error)

    def test_put_replaces_all_of_a_file_and_not_a_directory(self):
        self.machine.write_file("/tmp/a", b"0123456789")
        self.machine.write_file("/tmp/a", b"AB")
        self.assertEqual(self.machine.read_file("/tmp/a"), b"AB")
        with self.assertRaises(ValueError):
            self.machine.write_file("/tmp", b"hello")

    def test_a_power_cut_gives_back_the_room_of_the_files_it_takes(self):
        self.machine.limit_disk_space(20)
        for _ in range(6):
            self.machine.fail_power("/tmp", {"/tmp/big": bytes(8 * 4096)})
            f = self.machine.scripted_process("one").open("/tmp/o", "w")
            self.assertEqual(f.write(bytes(30 * 4096)), 12 * 4096)

    def test_a_whole_disk_can_be_replaced(self):
        self.machine.fail_power("/", {"/tmp/x": b"1"})
        self.assertEqual(self.machine.read_file("/tmp/x"), b"1")

    def test_a_path_that_ends_in_a_dot_names_no_directory_to_remove(self):
        self.one.make_directory("/tmp/d")
        self.refused("EINVAL", self.one.remove_directory, "/tmp/d/.")
        self.refused("EISDIR", self.one.open, "/tmp/new/", "w")
        self.assertNotIn("/tmp/new", self.machine.files)

    def test_a_lock_of_no_length_reaches_to_the_end_and_beyond(self):
        a, b = self.one.open("/tmp/f", "w+"), self.two.open("/tmp/f", "r+")
        self.assertTrue(a.lock(0, 0, wait=False))
        self.assertFalse(b.lock(10, 5, wait=False))

    def test_a_place_beyond_all_is_refused(self):
        f = self.one.open("/tmp/f", "w+")
        self.refused("EINVAL", f.write, b"abc", at=2**64 - 1)
        self.refused("EINVAL", f.read, 10, at=2**64 - 1)
        self.refused("EINVAL", f.write, b"abc", at=2**63 - 2)

    def test_apfs_counts_what_reads_the_same_once(self):
        w, m = world("Hello", disk="apfs")
        f = m.scripted_process("one").open("/tmp/f", "w")
        f.write(bytes(40 * 4096))
        self.assertLess(len(m.after_power_cuts("/tmp", max_states=10)), 10)

    def test_the_clock_can_not_be_slewed_backwards(self):
        with self.assertRaises((ValueError, determino.NotModelled)):
            self.world.step(f"slew 0/{-2**63}")


class Net(unittest.TestCase):
    def test_a_connection_that_was_idle_is_not_given_up_when_it_is_first_written_to(self):
        w = determino.World()
        a, b = w.toy("exit\n"), w.toy("exit\n")
        listener = b.scripted_process("b").listen(80)
        caller = a.scripted_process("a")
        caller.connect(80, b, now=False)
        w.run()
        client = caller.answer()
        listener.accept()
        a.advance_time(2000)
        w.disconnect(a, b)
        client.write(b"hi")
        self.assertFalse([s for s in w.possible_steps() if s.startswith("give-up")])
        a.advance_time(2000)
        self.assertTrue([s for s in w.possible_steps() if s.startswith("give-up")])

    def test_what_a_script_sends_over_a_link_with_latency_takes_that_time(self):
        w = determino.World()
        a, b = w.toy("exit\n"), w.toy("exit\n")
        w.set_latency(a, b, 0.2)
        listener = b.scripted_process("b").listen(80)
        caller = a.scripted_process("a")
        caller.connect(80, b, now=False)
        start = a.monotonic_time
        w.run()
        client = caller.answer()
        self.assertAlmostEqual(a.monotonic_time - start, 0.6, places=6, msg="there, back, and the greeting there")
        server = listener.accept()
        client.write(b"hi")
        w.set_latency(a, b, 0)
        self.assertEqual([s.split()[0] for s in w.possible_steps()], ["tick"], "it is on its way")
        w.run()
        self.assertEqual((server.read(), round(a.monotonic_time - start, 6)), (b"hi", 0.8))
        with self.assertRaises(ValueError):
            w.set_latency(a, a, 1)

    def test_what_is_in_flight_and_what_waits_to_be_accepted(self):
        w = determino.World()
        a, b = w.toy("exit\n"), w.toy("exit\n")
        listener = b.scripted_process("b").listen(80)
        caller = a.scripted_process("a")
        caller.connect(80, b, now=False)
        w.step("0/1/0")
        [syn] = w.in_flight()
        self.assertEqual((syn.protocol, syn.flags, syn.data, syn.arrives), ("tcp", ["SYN"], b"", None))
        w.run()
        client = caller.answer()
        waits = next(s for s in w.sockets() if s.state == "listening")
        self.assertEqual(waits.accept_queue, 1)
        self.assertIn(f"accept queue 1 of {waits.backlog}", str(waits))
        listener.accept()
        w.set_latency(a, b, 0.25)
        client.write(b"hello")
        [sent] = w.in_flight()
        self.assertEqual((sent.flags, sent.data, sent.machine), ([], b"hello", 0))
        self.assertAlmostEqual(sent.arrives, a.monotonic_time + 0.25, places=3)
        self.assertRegex(str(sent), r"^tcp \S+ -> \S+:80: 5 bytes, arrives at \d+\.\d+ s$")
        ends = {(s.machine, s.number): s.peer for s in w.sockets() if s.state == "connected"}
        self.assertTrue(ends and all(ends[peer] == end for end, peer in ends.items()))

    def test_a_link_of_some_bandwidth_sends_one_after_the_other(self):
        w = determino.World()
        a, b = w.toy("exit\n"), w.toy("exit\n")
        listener = b.scripted_process("b").listen(80)
        caller = a.scripted_process("a")
        clients, servers = [], []
        for _ in range(2):
            caller.connect(80, b, now=False)
            w.run()
            clients.append(caller.answer())
            servers.append(listener.accept())
        w.set_bandwidth(a, b, 1000)
        w.set_latency(a, b, 0.5)
        start = a.monotonic_time
        clients[0].write(b"x" * 2000)
        clients[1].write(b"y" * 1000)
        came = []
        while len(came) < 3000:
            w.run(max_steps=1)
            for s in servers:
                try:
                    data = s.read()
                except determino.NotReached:
                    continue
                came += [(bytes([c]), round(a.monotonic_time - start, 3)) for c in data]
        # The first in two segments, and the second connection waits for the link.
        self.assertEqual(sorted(set(came), key=lambda c: c[1]), [(b"x", 1.96), (b"x", 2.5), (b"y", 3.5)])
        self.assertIn("latency 500 ms, bandwidth 1000 bytes/s", a.look("links"))
        w.set_bandwidth(a, b, None)
        self.assertNotIn("bandwidth", a.look("links"))
        with self.assertRaises(ValueError):
            w.set_bandwidth(a, b, 0)

    def test_cut_and_mend_take_a_connection_that_is_cut_one_way(self):
        w = determino.World()
        a, b = w.toy("exit\n"), w.toy("exit\n")
        w.step("cut 0/1")
        w.disconnect(a, b)
        w.step("mend 0/1")
        w.reconnect(a, b)
        # Both ways are open: there is nothing to mend.
        for way in "0/1", "1/0":
            with self.assertRaises(ValueError):
                w.step(f"mend {way}")


@unittest.skipIf(is_for_windows(), "its words for a full disk are others")
class Calls(unittest.TestCase):
    def at_its_write(self, what):
        jvm = determino.World().java(CLASSES, "Refused", arguments=[what])
        jvm.main.until("Refused.asks").until(determino.text("write fd"))
        return jvm

    def test_a_system_call_fails_as_a_script_says(self):
        jvm = self.at_its_write("stream")
        self.assertEqual(jvm.main.possible_errors[0], "ENOSPC")
        with self.assertRaises(ValueError):
            jvm.main.fail("ENONSENSE")
        jvm.main.fail("ENOSPC")
        jvm._world.run()
        self.assertEqual(jvm.console, "stream: java.io.IOException: No space left on device\nagain: 10\n")

    def test_a_write_does_only_a_part(self):
        jvm = self.at_its_write("channel")
        with self.assertRaises(determino.NotReached):
            jvm.main.short_io(10)
        jvm.main.short_io(3)
        self.assertEqual(jvm.main.possible_errors, [])
        jvm._world.run()
        self.assertEqual(jvm.console, "channel: 3 of 10\nagain: 10 of 10\n")


if __name__ == "__main__":
    unittest.main()

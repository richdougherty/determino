"""python3 -m unittest discover tests, after build.sh. The programs are those of ../guests."""
import os
import pathlib
import subprocess
import sys
import tempfile
import unittest

HERE = pathlib.Path(__file__).parent
sys.path.insert(0, str(HERE.parent))

import determino  # noqa: E402

GUESTS = str(HERE.parent.parent / "guests" / "classes")


def said(machine):
    """Its console. With a JDK for Windows it is a Windows machine, and lines end as they do there."""
    return machine.console.replace("\r\n", "\n")


def world(main, **options):
    w = determino.World()
    return w, w.java(GUESTS, main, **options)


class Binding(unittest.TestCase):
    def test_a_profile_says_where_the_steps_went_and_changes_nothing(self):
        w, jvm = world("PutOff", memory="x86")
        other = w.copy()
        plain = other.run()
        with w.profile(every=1) as p:
            ended = w.run()
        self.assertTrue(w.same_as(other))
        self.assertEqual((ended.reason, ended.steps), (plain.reason, plain.steps))
        # What isn't a thread's own step isn't in it: a store that reaches memory, say.
        self.assertLess(0.9 * ended.steps, p.steps)
        self.assertLessEqual(p.steps, ended.steps)
        self.assertIn("Thread-0", p.by("thread"))
        self.assertLess(0, p.by("within")["PutOff.goes"])
        self.assertLessEqual(p.by()["PutOff.goes"], p.by("within")["PutOff.goes"])
        self.assertEqual({"own", "load", "store"}, set(list(p.by("kind"))[:3]))
        with tempfile.TemporaryDirectory() as d:
            p.save(os.path.join(d, "putoff.txt"))
            with open(os.path.join(d, "putoff.txt")) as f:
                self.assertTrue(any(line.startswith("Thread-0;") and "PutOff.goes " in line for line in f))

    def test_a_profile_of_some_steps_is_near_that_of_more_and_the_same_each_time(self):
        def seen(every):
            w, jvm = world("Digests")
            with w.profile(every) as p:
                w.run()
            return p
        more, some = seen(101), seen(1009)
        self.assertEqual(some.samples, seen(1009).samples)
        self.assertLess(abs(more.steps - some.steps), 2 * 1009)
        first = list(more.by())[0]
        self.assertEqual(first, list(some.by())[0])
        self.assertLess(abs(more.by()[first] - some.by()[first]), 0.02 * more.steps)

    def test_a_program_that_only_looks_round_now_and_then_rests(self):
        w, jvm = world("Idles")
        ended = w.run(until=determino.method("Idles$Work.does"))
        self.assertEqual((ended.thread, ended.thread.calls[0].method), (jvm.main, "does"))
        self.assertEqual(w.run(seconds=59).reason, "rests")
        self.assertEqual(jvm.static_field("Idles.rounds"), 0)
        self.assertEqual(w.run(seconds=121).reason, "rests")
        self.assertEqual(jvm.static_field("Idles.rounds"), 2)
        with self.assertRaisesRegex(determino.NotReached, "there are main, looks round"):
            jvm.begin("worker", max_steps=1_000_000)

    def test_of_several_threads_of_a_name_none_is_taken(self):
        w, jvm = world("OneName")
        w.run()
        with self.assertRaisesRegex(ValueError, "there are 2 threads named 'worker'"):
            jvm.thread("worker")
        self.assertEqual([t.name for t in jvm.threads], ["main", "worker", "worker"])

    def test_a_class_path_of_this_computer_gives_calls_and_fields_the_same_names(self):
        w = determino.World()
        jvm = w.java(os.pathsep.join(["no-such.jar", GUESTS]), "OneName")
        w.run()
        worker = jvm.threads[-1]
        self.assertEqual(jvm.static_field("OneName.started"), 1)
        self.assertTrue(worker.is_in("LockSupport.park") and worker.is_in("Thread.run"))
        self.assertFalse(worker.is_in("OneName.main"))
        begun = determino.World()
        main = begun.java(os.pathsep.join(["no-such.jar", GUESTS]), "OneName").main
        main.until("OneName.main")
        self.assertEqual((main.calls[0].class_name, main.calls[0].loader is None), ("OneName", False))

    def test_a_thread_that_waits_for_its_own_stores_says_so(self):
        w, jvm = world("OneName", memory="x86")
        with self.assertRaisesRegex(determino.NotReached, "waiting for its own stores"):
            jvm.main.step(100_000_000)

    def test_a_program_runs_to_its_end(self):
        w, jvm = world("Given", arguments=["one", "two words"], options=["-Da.b=1"], processors=3)
        self.assertEqual(w.run().reason, "rests")
        self.assertEqual(jvm.status, 0)
        self.assertEqual(jvm.console.splitlines()[:2], ["[one, two words] String[]", "a.b=1"])
        self.assertEqual(jvm.threads, [])

    def test_a_lock_of_a_process_that_is_killed_goes_to_the_next(self):
        w = determino.World()
        disk = "C:\\" if os.path.exists(os.path.join(os.environ.get("JAVA_HOME", ""), "bin", "java.exe")) else "/tmp"
        m = w.java(GUESTS, "Takes", arguments=[disk, "one", "waits"])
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
        disk = "C:\\" if os.path.exists(os.path.join(os.environ.get("JAVA_HOME", ""), "bin", "java.exe")) else "/tmp/"
        m = w.java(GUESTS, "Takes", arguments=[disk, "one"])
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
        self.assertTrue(w.same_as(as_it_was))
        turns.lock(100, 1, now=False)
        copy = w.copy()
        for world in w, copy:
            scripted = world.machines[0].processes[1]
            with self.assertRaises(determino.NotReached):
                scripted.answer()
            world.run()
            self.assertIs(scripted.answer(), True)
            self.assertEqual(scripted.file(3), determino.File(scripted, 3))
            scripted.print("saved\n")
            scripted.exit(2)
            self.assertEqual((scripted.status, scripted.output, said(world.machines[0])),
                             (2, "saved\n", "one has turn 42\none is done\nsaved\n"))
            with self.assertRaises(ValueError):
                scripted.list(disk)
        self.assertTrue(w.same_as(copy))

    def test_a_script_plays_what_a_program_starts_and_asks_that_to_end(self):
        is_windows = os.path.exists(os.path.join(os.environ.get("JAVA_HOME", ""), "bin", "java.exe"))
        w = determino.World()
        m = w.java(GUESTS, "Consults", arguments=["oracle", "-v"], environment={"NAME": "value", "PATH": "C:\\opt" if is_windows else "/opt"})
        m.register_program("C:\\opt\\oracle.exe" if is_windows else "/opt/oracle")
        w.run(hold=["time"])
        oracle = m.processes[-1]
        self.assertEqual((oracle.command, oracle.number), (["oracle", "-v"], 1))
        self.assertEqual((oracle.file(0).read(100), oracle.file(0).read(100)), (b"question\n", b""))
        oracle.file(1).write("answer\n")
        oracle.file(2).write("doubt\n")
        oracle.exit(3)
        w.run(until=m.says("waits"))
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

    def test_a_script_plays_both_ends_of_a_connection(self):
        w, server = world("Machines", arguments=["stream"], name="m0")
        client = w.machine("m1").scripted_process("client")
        with self.assertRaises(ConnectionRefusedError):
            client.connect(7001, server, now=False)
            w.run(hold=["time"])
            client.answer()
        client.connect(7000, server, now=False)
        w.run(hold=["time"])
        s = client.answer()
        with self.assertRaises(determino.NotReached):
            s.read()
        s.write(b"\x07")
        w.run(hold=["time"])
        self.assertEqual((s.read(), s.read()), (b"\x02", b""))
        self.assertIn("heard 7 from m1", server.console)
        # And the other way round: a process that is scripted listens.
        port = client.listen(9000)
        port.accept(now=False)
        other = server.scripted_process("other")
        other.connect(9000, client.machine, now=False)
        w.run(hold=["time"])
        a, b = client.answer(), other.answer()
        b.write("text é")
        b.shutdown_output()
        w.run(hold=["time"])
        self.assertEqual((a.read(), a.read()), ("text é".encode(), b""))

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

    def test_a_script_makes_both_threads_read_zero(self):
        w, jvm = world("Buffers", memory="x86")
        a, b = jvm.begin("Thread-0"), None
        a.until("load Buffers.y").step()
        self.assertEqual(a.calls[0].method, "lambda$main$0")
        b = jvm.begin("Thread-1", hold=[a])
        b.until("load Buffers.x").step()
        self.assertEqual((jvm.static_field("Buffers.x"), jvm.static_field("Buffers.y")), (0, 0))
        w.run()
        self.assertEqual(said(jvm), "0,0\n")

    def test_a_machine_has_ipv6_if_it_is_told_to(self):
        said_first = {}
        for ipv6 in (False, True):
            w, jvm = world("BothKinds", ipv6=ipv6)
            w.run()
            said_first[ipv6] = said(jvm).splitlines()[0]
        self.assertEqual(said_first, {
            False: 'every address of "localhost": [localhost/127.0.0.1]',
            True: 'every address of "localhost": [localhost/127.0.0.1, localhost/0:0:0:0:0:0:0:1]'})

    def test_a_long_comes_in_two_halves_on_32_bits(self):
        # The one thread has stored the high half when the other loads both.
        for memory in "x86", "armv7":
            try:
                w, jvm = world("TwoWords", arguments=["static"], memory=memory, bits=32)
            except ValueError as e:
                # JAVA_HOME's JDK is this computer's, and that may be one for macOS or Windows.
                self.assertIn("needs a JDK for Linux", str(e))
                continue
            a = jvm.begin("Thread-0").until("store TwoWords.all")
            if memory == "x86":
                a.high_first()
                jvm.settle()
            else:
                # The low half can be put off there, and that is how the high one comes first.
                a.put_off().step()
            jvm.begin("Thread-1", hold=[a]).alone()
            w.run()
            self.assertEqual(said(jvm), "ffffffff00000000\n", memory)
        with self.assertRaises(ValueError):
            world("TwoWords", bits=16)

    def test_two_threads_remove_from_a_queue_of_openj9s(self):
        # Both are woken for the one reference. The second goes on without, but for HotSpot.
        folder = str(HERE.parent.parent / "guests" / "openj9" / "classes")
        for options, nothing in ({"jvm": "openj9"}, 1), ({"jvm": "openj9", "quirks": {"openj9-remove-null": False}}, 0), ({}, 0):
            w = determino.World()
            try:
                jvm = w.java(folder, "Removes", **options)
            except ValueError as e:
                self.assertIn("is here only for Linux on 64 bits", str(e))
                continue
            w.run()
            self.assertEqual(said(jvm), f"a reference: 1, nothing: {nothing}\n", options)
        with self.assertRaises(ValueError):
            world("Given", jvm="jikes")

    def test_a_full_disk_takes_a_part_of_a_write_and_then_nothing(self):
        w, jvm = world("Full", arguments=["/tmp"])
        # JAVA_HOME's JDK may be one for macOS or Windows, whose disks always have room.
        if "linux-listener-end" not in jvm.quirks:
            with self.assertRaises(ValueError):
                jvm.limit_disk_space(1)
            return
        jvm.limit_disk_space(1)
        w.run()
        said = jvm.console.splitlines()
        self.assertEqual(said[:2], ["a: 4096", "b in part: java.io.IOException: No space left on device"])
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

    def test_threads_are_taken_as_they_begin_and_run_to_their_end(self):
        w, jvm = world("Buffers")
        b, a = jvm.begin_all("Thread-1", "Thread-0")
        self.assertEqual([a.who, b.who], [(0, 0, 1), (0, 0, 2)])
        ended = w.run(until={b: determino.ENDS}, hold=[a])
        self.assertEqual((ended.thread.who, b.is_gone, a.is_gone, a.next_step), (b.who, True, False, "own "))
        with self.assertRaises(determino.NotReached):
            jvm.begin_all("Thread-7")
        with self.assertRaisesRegex(determino.NotReached, "limit after 10 steps"):
            world("Counter")[1].begin("Thread-0", max_steps=10)

    def test_a_script_says_what_a_collection_takes_and_in_which_order(self):
        w, jvm = world("Goes", gc=True)
        jvm.main.until(determino.text("Goes.asked = 1"))
        found = {g.object.name: g for g in jvm.would_clear() if g.object._class == "Goes$Node"}
        self.assertEqual(list(found), ["above", "below", "other"])
        [mine] = [i for i in jvm.main.idle_locals if getattr(i.object, "name", None) == "mine"]
        jvm.main.forget(mine)
        jvm.collect(keep=[found["above"]], first=[found["other"]])
        w.run()
        self.assertEqual(said(jvm), "above there; below there; other gone; mine gone;  mine other\n")

    def test_what_a_socket_sends_arrives_when_the_script_says_so(self):
        # One thread writes a byte on each of two connections; then the other reads from both, the second first.
        for still, expected in ([], "1, 1 | 1, 1\n"), (["network"], "0, 0 | 1, 1\n"):
            w, jvm = world("Connections", arguments=["overtaken"])
            writes, reads = jvm.begin_all("Thread-0", "Thread-1")
            w.run(until={writes: determino.ENDS}, hold=[reads, *still])
            on_its_way = [s for s in w.possible_steps() if s.startswith("arrive ")]
            self.assertEqual(bool(on_its_way), bool(still))
            second_only = w.copy()
            w.run(hold=still)
            self.assertEqual(said(jvm), expected)
        second_only.step(on_its_way[1])
        second_only.run(hold=["network"])
        self.assertEqual(said(second_only.machines[0]), "1, 0 | 1, 1\n")

    def test_a_run_goes_on_until_a_machine_says_something(self):
        w, a = world("Echo")
        b = w.java(GUESTS, "Echo")
        a.type("one\ntwo\n")
        b.type("two\n")
        ended = w.run(until=a.says("said two"))
        self.assertEqual((ended.thread.who, ended.point, said(a)), ((0, 0, 0), a.says("said two"), "you said one\nyou said two\n"))
        self.assertEqual(w.run().reason, "rests")
        self.assertEqual(said(b), "you said two\n")
        # What was said before doesn't count.
        self.assertEqual(w.run(until=determino.says("two")).reason, "rests")
        b.type("two\n")
        self.assertEqual(w.run(until=determino.says("two")).thread.who, (1, 0, 0))

    def test_links_are_cut_and_mended_both_ways(self):
        w, a = world("Echo")
        b = w.java(GUESTS, "Echo")
        before, one_way = w.copy(), w.copy()
        w.cut(a, b)
        one_way.step("cut 0/1")
        self.assertFalse(w.same_as(before) or w.same_as(one_way))
        one_way.step("cut 1/0")
        self.assertTrue(w.same_as(one_way))
        w.mend(a, b)
        self.assertTrue(w.same_as(before))

    def test_a_copy_goes_its_own_way_and_a_saved_world_is_the_same(self):
        w, jvm = world("Buffers")
        w.run(until="Buffers:16")
        other = w.copy()
        self.assertTrue(w.same_as(other))
        w.run()
        self.assertFalse(w.same_as(other))
        with tempfile.TemporaryDirectory() as directory:
            other.save(f"{directory}/world")
            again = determino.World.load(f"{directory}/world")
        self.assertTrue(again.same_as(other))
        again.run()
        self.assertTrue(again.same_as(w))

    def test_calls_lead_to_objects(self):
        w, jvm = world("Buffers")
        at = w.run(until="Buffers.main:16")
        self.assertEqual((at.thread, at.point), (jvm.main, determino.line("Buffers.main", 16)))
        call = jvm.main.calls[0]
        self.assertEqual((call.class_name, call.method, call.line), ("Buffers", "main", 16))
        self.assertEqual(list(call.local(0)), [])
        thread = call.local(1)
        self.assertEqual((thread._class, thread.name), ("java.lang.Thread", "Thread-0"))
        with self.assertRaises(AttributeError):
            thread.nothing

    def test_a_method_is_compiled_in_the_ways_that_were_asked_for(self):
        w, jvm = world("Moves$Waits")
        a = jvm.begin("Thread-0").until("Moves$Waits.a")
        with self.assertRaises(ValueError):
            jvm.compile("Moves$Waits.nothing")
        with self.assertRaises(ValueError):
            jvm.compile("Moves$Waits.a", loops=1)
        asked = []
        compiled = jvm.compile("Moves$Waits.a", loop=lambda what: asked.append(what) or 1)
        self.assertEqual([(about, taken) for about, taken, _, _ in compiled.choices if about == "loop"], [("loop", 1)])
        self.assertEqual(asked, [what for about, _, _, what in compiled.choices if about == "loop"])
        self.assertIn(compiled.number, jvm.compile_variants("Moves$Waits.a", "loop"))
        self.assertIn(f"compiled from 0 with {compiled.number}", jvm.code("Moves$Waits.a"))
        self.assertIn("loop 1 of", repr(compiled))
        # The thread was in the method already, so it is in the interpreter still.
        self.assertIn("loop", [choice[0] for choice in a.compile_loop().choices])
        jvm.discard("Moves$Waits.a")
        w.run()
        self.assertEqual(jvm.status, 0)

    def test_hotspots_own_code_for_a_method_is_switched_off_at_the_start_or_later(self):
        steps = []
        method = "sun.security.provider.SHA2.implCompress0"
        for options, later in (((), None), (["-XX:-UseSHA256Intrinsics"], None), ((), "UseSHA256Intrinsics"), ((), method), ((), "all")):
            w = determino.World()
            jvm = w.java(GUESTS, "Hashed", options=options)
            if later:
                self.assertEqual(set(jvm.intrinsics.values()), {"element"})
                jvm.intrinsic(later, on=False)
            self.assertEqual(jvm.intrinsics["UseSHA256Intrinsics"], "off" if options or later else "element")
            self.assertEqual(jvm.intrinsics["UseSHA512Intrinsics"], "off" if later == "all" else "element")
            steps.append(w.run().steps)
            self.assertIn("saw ", jvm.console)
        self.assertEqual(steps[1:4], [steps[1]] * 3)
        self.assertGreater(steps[1], steps[0] + 10_000)
        # Other methods are in Java then, too.
        self.assertGreater(steps[4], steps[1])
        with self.assertRaises(ValueError):
            jvm.intrinsic("UseSHA", on=False)

    def test_the_steps_of_a_sum_are_chosen(self):
        taken = []
        for steps in ("element", "word", "whole"):
            w = determino.World()
            jvm = w.java(GUESTS, "Sums", arguments=["CRC32", "0", "8"])
            jvm.intrinsic("java.util.zip.CRC32.updateBytes0", steps=steps)
            self.assertEqual(jvm.intrinsics["UseCRC32Intrinsics"], steps)
            taken.append(w.run().steps)
            self.assertIn("saw ", jvm.console)
        self.assertEqual(sorted(taken, reverse=True), taken)
        with self.assertRaisesRegex(ValueError, "can't be whole"):
            jvm.intrinsic("UseSHA256Intrinsics", steps="whole")

    def test_a_quick_part_of_a_run_leaves_everything_as_it_was(self):
        for memory in ("x86", "power"):
            w = determino.World()
            jvm = w.java(GUESTS, "PutOff", memory=memory)
            jvm.intrinsic("UseSHA256Intrinsics", on=False)
            before = jvm.intrinsics
            with jvm.quick():
                self.assertEqual(jvm.intrinsics["UseCRC32Intrinsics"], "whole")
                self.assertEqual(jvm.intrinsics["UseSHA256Intrinsics"], "off")
                with jvm.quick():
                    a = jvm.begin("Thread-0").until("store PutOff.plain")
                a.step()
                self.assertFalse([s for s in w.possible_steps() if s.startswith(("drain", "reach"))])
            self.assertEqual(jvm.intrinsics, before)
            # Now it is the processor's again: a store waits, or can be put off.
            a.until("store PutOff.after")
            if memory == "power":
                self.assertIn("later 0/0/1", w.possible_steps())
            else:
                a.step()
                self.assertIn("drain 0/0/1", w.possible_steps())
            w.run()
            self.assertEqual(jvm.console.split(), ["4"])

    def test_the_quick_compiler_can_give_a_thread_its_own_old_value(self):
        w, jvm = world("Quick")
        jvm.main.until("new Thread")
        jvm.compile_quickly("Quick.one")
        self.assertIn("compiled from 0 quickly", jvm.code("Quick.one"))
        jvm.main.until("store Quick.w")
        jvm.thread("Thread-0").alone()
        w.run()
        # Java would have it find 12.
        self.assertEqual(jvm.console.splitlines()[4], "11")

    def test_a_quirk_is_as_in_the_release_or_switched(self):
        self.assertTrue(world("Quick")[1].quirks["c1-keeps-own-stores"])
        w, jvm = world("Quick", quirks={"c1-keeps-own-stores": False})
        self.assertFalse(jvm.quirks["c1-keeps-own-stores"])
        jvm.main.until("new Thread")
        jvm.compile_quickly("Quick.one")
        jvm.main.until("store Quick.w")
        jvm.thread("Thread-0").alone()
        w.run()
        self.assertEqual(jvm.console.splitlines()[4], "12")
        with self.assertRaisesRegex(ValueError, "there is no quirk c2"):
            world("Quick", quirks={"c2": True})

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

    def test_a_run_holds_threads_the_disk_the_network_and_time_and_nothing_else(self):
        w, _ = world("Buffers")
        with self.assertRaises(ValueError):
            w.run(hold=["disks"])

    def test_a_thread_that_has_not_begun_is_not_there(self):
        _, jvm = world("Buffers")
        with self.assertRaises(determino.NotReached):
            jvm.thread("Thread-0")
        begun = jvm.begin("Thread-0")
        self.assertEqual(jvm.thread("Thread-0"), begun)
        self.assertEqual(jvm.begin("Thread-0"), begun)  # It still stands at its beginning.
        begun.step()
        with self.assertRaisesRegex(determino.NotReached, "started earlier"):
            jvm.begin("Thread-0")

    def test_a_disk_nobody_knows_is_refused(self):
        with self.assertRaises(ValueError):
            world("Buffers", disk="ntfs")

    def test_what_a_power_cut_left_can_be_put_on_another_machine(self):
        left = {"/data/empty": None, "/data/log": b"abc", "/data/logs/1": b""}
        _, jvm = world("Buffers", disk="ext4")
        for path, contents in left.items():
            jvm.put(path, contents)
        self.assertEqual(jvm.after_power_cuts("/data"), [{**left, "/data/logs": None}])
        with self.assertRaises(ValueError):
            jvm.put("/data/log", None)

    def test_a_second_machine_draws_other_random_numbers(self):
        w = determino.World()
        first, second, third = [w.java(GUESTS, "Orders", seed=seed) for seed in (None, None, 1)]
        w.run()
        self.assertNotEqual(first.console, second.console)
        self.assertEqual(second.console, third.console)
        alone, jvm = world("Orders")
        alone.run()
        self.assertEqual(jvm.console, first.console)

    def test_what_cannot_happen_is_an_error(self):
        w, jvm = world("Buffers")
        a = jvm.begin("Thread-0")
        with self.assertRaises(determino.NotReached):
            a.until("Buffers.main")
        with self.assertRaises(determino.NotReached):
            jvm.begin("nobody")
        for wrong in ["9/9/9", "nonsense"]:
            with self.assertRaises(ValueError):
                w.step(wrong)
        with self.assertRaises(ValueError):
            jvm.static_field("Buffers.none")
        with self.assertRaises(ValueError):
            w.run(until="load")

    def test_each_component_shows_its_state(self):
        _, jvm = world("Buffers", memory="arm")
        for component in determino.COMPONENTS:
            self.assertIsInstance(jvm.look(component), str)


class Findings(unittest.TestCase):
    """Each script under findings prints the same as the last time that somebody read it."""

    def test_all(self):
        for script in sorted(HERE.parent.glob("findings/*/run.py")):
            with self.subTest(script.parent.name):
                environment = {**os.environ, "PYTHONPATH": str(HERE.parent)}
                out = subprocess.run([sys.executable, script], capture_output=True, env=environment)
                self.assertEqual(out.stderr, b"")
                # On Windows both the program and Python end lines with a carriage return.
                self.assertEqual(out.stdout.decode().replace("\r", ""), (script.parent / "expected").read_text(encoding="utf-8"))


class Examples(unittest.TestCase):
    def test_all(self):
        """Each faulty one goes wrong as it did, and the right one beside it doesn't."""
        script = HERE.parent / "examples/run.py"
        environment = {**os.environ, "PYTHONPATH": str(HERE.parent)}
        out = subprocess.run([sys.executable, script], capture_output=True, text=True, env=environment)
        wrong = [line for line in out.stdout.splitlines() if not line.startswith("ok ")]
        self.assertEqual((wrong, out.returncode), ([], 0), out.stderr)


if __name__ == "__main__":
    unittest.main()

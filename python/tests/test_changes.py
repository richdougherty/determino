"""What a run changed, who stored a value, and which faults can be brought about."""
import pathlib
import unittest

from support import CLASSES, temporary_directory, world

import determino

DEBUGGED = pathlib.Path(__file__).resolve().parents[2] / "tests" / "guests" / "debugged"


def till():
    w = determino.World()
    m = w.java(str(DEBUGGED / "files"), "shop.Till")
    main = m.threads[0]
    main.until("shop.Till:31")
    return w, m, main


class Changes(unittest.TestCase):
    def test_what_a_run_changed_is_found_by_comparing_with_a_copy(self):
        w, m, main = till()
        before = w.copy()
        self.assertEqual(w.changes_shown(before), "")
        main.until("shop.Till:36")
        changes = w.changes_since(before)
        balance = [c for c in changes["cells"] if c["name"].endswith(".balance")]
        self.assertEqual([(c["before"], c["after"], c["size"]) for c in balance], [(0, 3, 8)])
        self.assertTrue(any(o["name"].startswith("java.lang.Thread@") for o in changes["created"]))
        self.assertEqual(changes["threads"][0][0], [0, 0, 0])
        self.assertIn(".balance = 3 (was 0)\n", w.changes_shown(before))

    def test_an_observed_world_says_who_stored_a_value_and_where_an_object_was_made(self):
        w, m, main = till()
        before, plain = w.copy(), w.copy()
        self.assertFalse(w.observed)
        w.observe()
        main.until("shop.Till:36")
        plain.machines[0].threads[0].until("shop.Till:36")
        self.assertTrue(w.observed and w.state_equals(plain))
        changes = w.changes_since(before)
        balance = next(c for c in changes["cells"] if c["name"].endswith(".balance"))
        origin = w.last_writer(m, balance["at"])
        self.assertEqual(origin["thread"], (0, 0, 0))
        self.assertRegex(origin["shown"], r'^0/0/0 "main" at shop\.Till\.pay:15, step \d+$')
        # A change by hand is no step of a thread's, neither now nor when the history is replayed.
        by_hand = w.copy()
        by_hand.machines[0].change(by_hand.machines[0].main.calls[0].local("till"), "balance", 5)
        changed = by_hand.last_writer(by_hand.machines[0], balance["at"])
        self.assertEqual(changed,
                         {"thread": None, "step": changed["step"], "shown": f"the debugger or a script, after step {changed['step']}"})
        thread = next(o for o in changes["created"] if o["name"].startswith("java.lang.Thread@"))
        self.assertRegex(w.allocation_site(m, thread["at"])["shown"], r" at shop\.Till\.main:34, step \d+$")
        self.assertIsNone(plain.last_writer(plain.machines[0], balance["at"]))
        w.tag(m, thread["at"], "other")
        self.assertEqual(w.tags(), [(0, 0, thread["at"], "other")])
        w.observe(False)
        self.assertIsNone(w.last_writer(m, balance["at"]))


    def test_who_stored_a_value_is_found_by_an_analysis_of_the_history(self):
        w, m, main = till()
        w.history = True
        main.until("shop.Till:36")
        analysis = w.analyze(origins=True)
        self.assertTrue(analysis.advance())
        found = analysis.world
        at = m.address_of(main.calls[0].local("till"), "balance")
        self.assertRegex(found.last_writer(found.machines[0], at)["shown"], r' at shop\.Till\.pay:15, step \d+$')

    def test_a_changed_value_is_written_by_its_kind_and_a_place_has_an_address(self):
        w, m, main = till()
        before = w.copy()
        w.observe()
        main.until("shop.Till:36")
        changes = w.changes_since(before)
        self.assertEqual(changes["threads"][0], [[0, 0, 0], {"Went": ["shop.Till.main:31", "shop.Till.main:36"]}])
        self.assertIn("thread 0/0/0: shop.Till.main:31 -> shop.Till.main:36\n", w.changes_shown(before))
        # The address of a field or an element is what `last_writer` takes.
        till_ = main.calls[0].local("till")
        balance = next(c for c in changes["cells"] if c["name"].endswith(".balance"))
        self.assertEqual(m.address_of(till_, "balance"), balance["at"])
        self.assertEqual(w.last_writer(m, m.address_of(till_, "balance"))["step"], w.last_writer(m, balance["at"])["step"])
        self.assertIsNone(w.last_writer(m, m.address_of(till_.coins, 1)))
        self.assertIsNone(w.last_writer(m, m.address_of("shop.Till.opened")))
        with self.assertRaises(ValueError):
            m.address_of(till_, "nothing")
        # The next payment puts a name into the list's array: a reference, which was null.
        before = w.copy()
        main.until("shop.Till:37")
        name = next(c for c in w.changes_since(before)["cells"] if c["before_shown"] == "null")
        self.assertEqual((name["after_shown"], name["before"]), ('"main"', 0))
        self.assertRegex(name["name"], r"^java\.lang\.Object\[\]@\d+\[3\]$")

    def test_a_file_that_was_written_and_synced(self):
        w, m = world("Journal", disk="ext4")
        writer = m.begin("Thread-0").until(f"changes file {temporary_directory()}/journal")
        while writer.file_syscall.call != "write":
            writer.step().until(f"changes file {temporary_directory()}/journal")
        before = w.copy()
        writer.step().until(f"changes file {temporary_directory()}/journal")
        written = w.copy()
        [file] = w.changes_since(before)["files"]
        self.assertEqual((file["name"], file["before"]["size"], file["after"]["size"], file["after"]["dirty_pages"]), (temporary_directory() + "/journal", 0, 8, 1))
        self.assertIn(f"file 0:{temporary_directory()}/journal = 8 bytes, 1 dirty page (was 0 bytes, not durable)\n", w.changes_shown(before))
        writer.step()
        w.run()
        self.assertIn(f"file 0:{temporary_directory()}/journal = 16 bytes (was 8 bytes, 1 dirty page)\n", w.changes_shown(written))
        self.assertEqual((w.changes_since(w.copy())["files"], w.changes_since(w.copy())["sockets"]), ([], []))

    def test_a_monitor_that_was_taken(self):
        w = determino.World()
        m = w.java(CLASSES, "Embrace")
        first = m.begin("left-first").until("lock Object")
        before = w.copy()
        first.step()
        [monitor] = [c for c in w.changes_since(before)["monitors"] if c["name"].startswith("java.lang.Object@")]
        self.assertEqual((monitor["before"], monitor["after"]), (None, {"owner": "/".join(map(str, first.who)), "entry_count": 1}))
        self.assertRegex(w.changes_shown(before), r"monitor java\.lang\.Object@\d+ = owned by 0/0/\d+ \(was not owned\)")

    def test_a_socket_that_received(self):
        w = determino.World()
        one = w.machine("m0")
        server, client = one.scripted_process("server"), w.machine("m1").scripted_process("client")
        port = server.listen(9000)
        unconnected = w.copy()
        client.connect(9000, one, now=False)
        w.run()
        a = client.answer()
        self.assertRegex(w.changes_shown(unconnected), r"socket .*:9000 = listening, 1 in the accept queue \(was listening\)")
        b = port.accept()
        before = w.copy()
        a.write("ping")
        w.run()
        changed = {c["after"]["recv_buffered"]: c for c in w.changes_since(before)["sockets"]}
        self.assertEqual((list(changed), changed[4]["machine"], changed[4]["before"]["recv_buffered"]), ([4], 0, 0))
        self.assertIn(" = connected, 4 bytes in receive buffer (was connected)\n", w.changes_shown(before))
        self.assertEqual(b.read(), b"ping")

    def test_who_stored_is_named_as_it_was_called_then(self):
        w = determino.World()
        m = w.java(str(DEBUGGED / "files"), "Embrace")
        w.observe()
        main = m.threads[0]
        main.until("Embrace:22")
        made = [o for o in w.changes_since(w.copy())["created"]]
        self.assertEqual(made, [])
        a = main.calls[0].values["a"]
        self.assertRegex(w.allocation_site(m, determino.address(a))["shown"], r'^0/0/0 "main" at Embrace\.main:20, step \d+$')
        # Once it has left `main`, the thread waits for the others to end, and what it did before is still `main`'s.
        w.run()
        self.assertTrue(main.ends_jvm)
        self.assertEqual([(x.thread.who, x.state) for x in w.thread_states()][0], ((0, 0, 0), "RUNNABLE"))
        self.assertRegex(w.allocation_site(m, determino.address(a))["shown"], r'^0/0/0 "main" at Embrace\.main:20, step \d+$')


class Faults(unittest.TestCase):
    def test_the_faults_that_can_be_done_now_are_listed(self):
        w, m = world("Hello")
        faults = w.faults()
        self.assertIn(("machine", "power 0", w.describe("power 0")), faults)
        self.assertIn("kill 0/0", [f[1] for f in faults if f[0] == "process"])

    def test_a_partition_cuts_the_links_between_groups_and_healing_mends_them(self):
        w, a = world("Hello")
        b = w.java(CLASSES, "Hello")
        w.java(CLASSES, "Hello")
        w.partition([a, b])
        cut = sorted(f[1] for f in w.faults() if f[1].startswith("mend "))
        self.assertEqual(cut, ["mend 0/2", "mend 1/2", "mend 2/0", "mend 2/1"])
        w.heal()
        self.assertEqual([f[1] for f in w.faults() if f[1].startswith("mend ")], [])


if __name__ == "__main__":
    unittest.main()

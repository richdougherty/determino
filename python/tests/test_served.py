"""A server that the script plays (`determino.Server`), and what it is built on: a scripted process that waits, and
`World.attach`, which gives it its turns."""
import time
import unittest

import support  # noqa: F401

import determino


def connected(world, server, name="client"):
    """A scripted client's connection to the server, and the server's end of it."""
    client = world.machine(name).scripted_process(name)
    client.connect(server.port, server.machine, now=False)
    world.run(hold=["time"])
    return client.answer(), server.connections[-1]


class Served(unittest.TestCase):
    def test_every_run_gives_the_server_its_turn_when_the_rest_can_go_no_further(self):
        world = determino.World()
        server = determino.Server(world, 6379)
        server.on_data = lambda connection, data: connection.send(b"+" + data.upper())
        mine, theirs = connected(world, server)
        mine.write(b"ping")
        world.run(hold=["time"])
        self.assertEqual(mine.read(), b"+PING")
        self.assertEqual(theirs.log, [("in", b"ping"), ("out", b"+PING")])
        self.assertEqual(server.transcript(), "0 <- b'ping'\n0 -> b'+PING'")

    def test_the_network_summary_counts_what_the_server_read_and_wrote(self):
        for kept in (False, True):  # The history done again is without the server's calls.
            with self.subTest(kept=kept):
                world = determino.World()
                world.history = kept
                world.observe(not kept)
                server = determino.Server(world, 6379)
                server.on_data = lambda connection, data: connection.send(b"+" + data)
                mine, theirs = connected(world, server)
                mine.write(b"ping")
                world.run(hold=["time"])
                self.assertEqual(mine.read(), b"+ping")
                summary = world.network_summary()
                self.assertTrue(summary.is_clean, summary)
                self.assertLessEqual({(f.written, f.read) for f in summary.flows}, {(4, 4), (5, 5)}, summary)

    def test_a_run_that_misses_its_point_says_which_reply_is_pending(self):
        world = determino.World()
        server = determino.Server(world, 6379)
        mine, theirs = connected(world, server)
        missed = lambda: "; ".join(world.run(until="begins reader", hold="time").diagnostics)
        self.assertNotIn("the server", missed())
        mine.write(b"ping")
        self.assertIn("the server on port 6379 has not replied to b'ping' on connection 0", missed())
        theirs.holding = True
        theirs.send(b"pong")
        self.assertIn("the server on port 6379 holds 1 reply until `release` on connection 0", missed())
        theirs.release()
        self.assertNotIn("the server", missed())

    def test_answers_are_kept_back_and_let_go_in_parts(self):
        world = determino.World()
        server = determino.Server(world, 6379)
        server.on_data = lambda connection, data: connection.send(data)
        mine, theirs = connected(world, server)
        theirs.holding = True
        mine.write(b"a")
        world.run(hold=["time"])
        mine.write(b"b")
        world.run(hold=["time"])
        with self.assertRaises(determino.NotReached):
            mine.read()
        theirs.release(1)
        world.run(hold=["time"])
        self.assertEqual(mine.read(), b"a")
        theirs.release()
        world.run(hold=["time"])
        self.assertEqual(mine.read(), b"b")

    def test_each_side_hears_of_the_others_close(self):
        world = determino.World()
        server = determino.Server(world, 6379)
        closed = []
        server.on_close = closed.append
        mine, theirs = connected(world, server)
        mine.close()
        world.run(hold=["time"])
        self.assertEqual((closed, theirs.open), ([theirs], False))
        mine, theirs = connected(world, server, "second")
        theirs.close()
        world.run(hold=["time"])
        self.assertEqual(mine.read(), b"")

    def test_a_send_on_a_closed_connection_says_so(self):
        world = determino.World()
        mine, theirs = connected(world, determino.Server(world, 6379))
        theirs.close()
        with self.assertRaisesRegex(ConnectionError, "^cannot send 4 bytes: connection 0 is closed$"):
            theirs.send(b"pong")

    def test_a_copy_of_the_world_gets_its_own_server_with_the_same_connections(self):
        world = determino.World()
        server = determino.Server(world, 6379)
        server.seen = []
        server.on_data = lambda connection, data: connection.server.seen.append(data)
        mine, theirs = connected(world, server)
        mine.write(b"one")
        world.run(hold=["time"])
        copy = world.copy()
        other = server.on(copy)
        other.connections[0].send(b"only in the copy")
        copy.run(hold=["time"])
        world.run(hold=["time"])
        with self.assertRaises(determino.NotReached):
            mine.read()
        self.assertEqual((server.seen, other.seen), ([b"one"], [b"one"]))
        self.assertEqual(len(theirs.log), 1)
        self.assertEqual(other.connections[0].log, [("in", b"one"), ("out", b"only in the copy")])

    def test_the_debugger_and_the_screen_open_on_the_program_and_name_the_server_as_played(self):
        from determino.debugger import Debugger
        from determino.screen import printed
        world = determino.World()
        server = determino.Server(world, 7000)
        server.on_data = lambda connection, data: connection.send(b"here\n")
        world.java(support.CLASSES, "AsksLater", arguments=[server.machine.address, "7000"])
        shown = printed("", 110, 22, world=world.copy())
        self.assertIn("  0: server (played by the script)", shown)
        self.assertIn("▶ 1: main", shown)
        self.assertIn("Where the script stands", shown)
        self.assertIn("answer: here", printed("c", 110, 22, world=world.copy()))
        said = []
        d = Debugger(world, None, said.append)
        d.command("threads")
        self.assertEqual(said[0], " 0/0/0 server (played by the script)")
        self.assertRegex(said[1], r"^\*1/0/0 main at ")
        del said[:]
        d.command("go")
        # The program is over. That the played server still waits is no rest of threads that nothing wakes.
        self.assertEqual([line.replace("\r", "") for line in said[1:]],
                         ["machine 1: the program exited with 0", "console 1| answer: here"], said)

    def test_a_copy_and_the_debugger_that_goes_back_have_the_server_played_on(self):
        from determino.debugger import Debugger
        world = determino.World()
        server = determino.Server(world, 7000)
        server.on_data = lambda connection, data: connection.send(b"here\n")
        world.java(support.CLASSES, "AsksLater", arguments=[server.machine.address, "7000"])
        console = lambda w: w.machines[1].console.replace("\r\n", "\n")       # the line ends of the host's system
        # The copy has a server of its own, without being asked for one: it answers there and only there.
        copy = world.copy()
        copy.run()
        self.assertEqual((console(copy), console(world)), ("answer: here\n", ""))
        self.assertEqual((len(server.on(copy).connections), len(server.connections)), (1, 0))
        # The debugger goes back by copies it kept, and the server of each plays on.
        lines = []
        d = Debugger(world, None, lines.append)
        d.command("go")
        self.assertEqual(console(d.world), "answer: here\n")
        d.command("back")
        self.assertEqual(console(d.world), "")
        d.command("go")
        self.assertEqual(console(d.world), "answer: here\n")
        # In itself such a world does not go back: the script's own state would stay where it is.
        with self.assertRaisesRegex(ValueError, "cannot rewind"):
            d.world.undo()

    def test_a_process_that_waits_is_woken_by_a_step_of_its_own_and_the_run_calls_what_is_attached(self):
        world = determino.World()
        machine = world.machine("server")
        process = machine.scripted_process("server")
        listener = process.listen(7000)
        watcher = process.watcher()
        watcher.watch(listener)
        process.wait_on(watcher)
        client = world.machine("client").scripted_process("client")
        client.connect(7000, machine, now=False)
        # With nothing attached, the run ends there and says which process was woken.
        ended = world.run()
        self.assertEqual((ended.reason, ended.thread, bool(ended)), ("scripted", None, False))
        self.assertEqual(ended.woken._id, process._id)
        self.assertEqual(process.woken(), [listener])
        self.assertIsNone(process.woken())
        listener.accept()
        # With something attached, the run calls it and goes on until the world rests.
        woken = []

        def serve():
            # What woke it has to be taken, or it is woken for the same again at once.
            files = process.woken()
            woken.append(files)
            for file in files or []:
                file.accept()

        world.attach(process, serve)
        client.file(client.answer().number).close()
        client.connect(7000, machine, now=False)
        self.assertEqual(world.run().reason, "idle")
        self.assertEqual([w for w in woken if w is not None], [[listener]])
        # No longer waiting, it is not woken.
        process.wait_on(None)
        client.file(client.answer().number).close()
        client.connect(7000, machine, now=False)
        del woken[:]
        self.assertEqual(world.run().reason, "idle")
        self.assertEqual([w for w in woken if w is not None], [])

    def test_an_answer_that_is_due_comes_before_a_timer_that_began_after_time_moved(self):
        # The program sleeps five seconds, asks, and waits a second for the answer. In one run with time moving, the
        # server has its turn when the program waits for the answer, before that second goes by.
        world = determino.World()
        server = determino.Server(world, 7000)
        server.on_data = lambda connection, data: connection.send(b"here\n")
        program = world.java(support.CLASSES, "AsksLater", arguments=[server.machine.address, "7000"])
        world.run()
        self.assertEqual(support.said(program), "answer: here\n")

    def test_a_timer_that_never_stops_ends_the_run_as_a_limit_and_soon(self):
        # A program with a timer that never stops never rests. Beside a played server such a run costs what it costs
        # without one: nothing is called from Python for a tick, and the run ends at its step limit.
        world = determino.World()
        determino.Server(world, 7000)
        world.java(support.CLASSES, "Ticks")
        began = time.process_time()
        ended = world.run()
        self.assertEqual(ended.reason, "limit")
        self.assertLess(time.process_time() - began, 30)

    def test_asking_when_nothing_has_arrived_costs_no_copy_of_the_world_and_keeps_the_last_answer(self):
        # A read or accept that would wait is refused without a copy of the world to take the try back. A copy takes
        # 0.6 ms for each megabyte that the programs have touched, and a server asks at every turn. Here, beside 64
        # megabytes, 300 askings with a copy each took some 20 seconds.
        world = determino.World()
        server = determino.Server(world, 7000)
        jvm = world.java(support.CLASSES, "Ticks", arguments=["64"])
        world.run(until=jvm.outputs("filled"), hold=["time"])
        mine, theirs = connected(world, server)
        mine.write(b"one")
        world.run(hold=["time"])
        self.assertEqual(theirs.log, [("in", b"one")])
        began = time.monotonic()
        for _ in range(300):
            self.assertFalse(server.serve())
        self.assertLess(time.monotonic() - began, 2.0)
        with self.assertRaises(determino.NotReached):
            theirs.file.read()
        self.assertEqual(server.process.answer(), b"one")       # what its last finished call gave
        mine.write(b"two")
        world.run(hold=["time"])
        self.assertEqual(theirs.log, [("in", b"one"), ("in", b"two")])

    def test_a_write_with_room_for_only_part_of_it_does_not_happen_and_leaves_the_world_as_it_was(self):
        # A write waits until all of it is in, so it is not known beforehand whether it would wait, as it is for a
        # read or an accept: it is tried on a copy of the world still. Without the copy the part that had room
        # was written, the process slept in the call, and nothing it was told after that was done.
        world = determino.World()
        server = determino.Server(world, 7000)
        mine, theirs = connected(world, server)
        as_it_was = world.copy()
        with self.assertRaises(determino.NotReached):
            theirs.file.write(b"x" * (8 << 20))
        self.assertTrue(world.state_equals(as_it_was))
        self.assertEqual(theirs.file.write(b"abc"), 3)
        world.run(hold=["time"])       # the way there
        self.assertEqual(mine.read(10), b"abc")


class DroppedReplies(unittest.TestCase):
    """`Pays` asks for a price, pays and asks again, each up to three times on a connection of its own."""

    def setUp(self):
        def on_data(connection, data):
            connection.server.asked.append(data)
            connection.send(b"100\n")

        self.world = determino.World()
        self.server = determino.Server(self.world, 7000)
        self.server.asked = []
        self.server.on_data = on_data
        self.jvm = self.world.java(support.CLASSES, "Pays", arguments=[self.server.machine.address, "7000"])

    def paid(self, world):
        world.run()
        return self.server.on(world).asked.count(b"pay 100\n")

    def test_the_one_run_differs_that_drops_the_reply_to_what_is_not_safe_to_repeat(self):
        before = self.world.where()
        for close in (False, True):
            found = self.server.each_dropped_reply(self.paid, close=close)
            self.assertEqual((found.baseline, len(found.replies), len(found.runs)), (1, 3, 3))
            self.assertEqual([(r.reply.number, r.reply.request, r.reply.data, r.outcome) for r in found.different], [(2, b"pay 100\n", b"100\n", 2)])
        self.assertEqual(str(found), "dropped 3 of 3 replies, one per run; 1 differs from the baseline 1\n"
                                     "without reply 2, b'100\\n' to b'pay 100\\n' on connection 1: 2")
        # The world itself did not move, and its server drops nothing.
        self.assertEqual((self.world.where(), self.server.connections), (before, []))
        self.assertEqual((self.paid(self.world), self.jvm.console.splitlines()), (1, ["price: 100", "pay: 100", "price: 100"]))

    def test_replies_are_chosen_by_what_was_asked(self):
        found = self.server.each_dropped_reply(self.paid, only=lambda reply: b"price" in reply.request)
        self.assertEqual(([r.reply.number for r in found.runs], found.different), ([1, 3], []))

    def test_a_failed_assertion_is_an_outcome_of_a_run_with_a_dropped_reply_but_not_of_the_baseline(self):
        def pays(times):
            def outcome(world):
                self.assertEqual(self.paid(world), times)
            return outcome
        found = self.server.each_dropped_reply(pays(1))
        self.assertEqual([(r.reply.number, r.outcome) for r in found.different], [(2, "AssertionError: 2 != 1")])
        with self.assertRaises(AssertionError):
            self.server.each_dropped_reply(pays(2))

    def test_an_outcome_that_copies_the_world_has_replies_counted_for_each_copy(self):
        def outcome(world):
            self.paid(world.copy())
            return self.paid(world)
        found = self.server.each_dropped_reply(outcome)
        self.assertEqual((len(found.replies), [r.reply.number for r in found.different]), (3, [2]))

    def test_an_outcome_that_depends_on_more_than_its_world_is_refused(self):
        def changing(connection, data):
            count.append(data)
            connection.send(b"%d\n" % len(count))
        count = []
        self.server.on_data = changing
        with self.assertRaisesRegex(ValueError, "must depend only on the world"):
            self.server.each_dropped_reply(self.paid)


class Splitting(unittest.TestCase):
    """`Commands` ends a command at CR, LF or both, but looks for the LF only in the part that it has just read."""
    DATA = b"GET\r\nSET\r\n"

    def setUp(self):
        self.world, self.jvm = support.world("Commands")
        self.world.run()
        client = self.jvm.scripted_process("client")
        client.connect(7000, now=False)
        self.world.run(hold=["time"])
        self.client = client.answer()

    def replies(self, world):
        world.run(hold=["time"])
        return self.client.on(world).read()

    def test_the_one_place_shows_where_the_program_reads_a_line_end_in_two_parts(self):
        before = self.world.where()
        found = self.client.each_split(self.DATA, self.replies)
        self.assertEqual((found.baseline, len(found.runs)), (b"<GET><SET>", 10))
        self.assertEqual([(r.at, r.outcome) for r in found.different],
                         [((4,), b"<GET><><SET>"), ((9,), b"<GET><SET><>"), (tuple(range(1, 10)), b"<GET><><SET><>")])
        self.assertEqual(str(found), "split 10 bytes in 10 ways, one per run; 3 differ from the baseline b'<GET><SET>'\n"
                                     "at 4: b'<GET><><SET>'\nat 9: b'<GET><SET><>'\nat every byte: b'<GET><><SET><>'\n"
                                     "first: b'GET\\r' | b'\\nSET\\r\\n'")
        self.assertEqual(self.world.where(), before)

    def test_pairs_of_places_and_places_of_ones_own(self):
        found = self.client.each_split(self.DATA, self.replies, cuts=2, at=[3, 4, 9])
        self.assertEqual([r.at for r in found.runs], [(3,), (4,), (9,), (3, 4), (3, 9), (4, 9)])
        self.assertEqual([r.at for r in found.different], [(4,), (9,), (3, 4), (3, 9), (4, 9)])
        with self.assertRaisesRegex(ValueError, "offsets from 1 to 9"):
            self.client.each_split(self.DATA, self.replies, at=[10])

    def test_a_connection_that_closes_in_the_middle(self):
        def ends(world):
            world.run()
            return world.machines[0].processes[0].status
        found = self.client.each_split(self.DATA, ends, truncate=True, at=[2, 5])
        self.assertEqual([r.at for r in found.runs], [(2,), (5,)])
        self.assertIn("truncated 10 bytes in 2 ways", str(found))

    def test_a_scripted_server_splits_what_it_sends(self):
        world = determino.World()
        server = determino.Server(world, 7000)
        client = world.machine("client").scripted_process("client")
        client.connect(7000, to=server.machine, now=False)
        world.run(hold=["time"])
        socket = client.answer()
        first = lambda world: socket.on(world).read()
        found = server.connections[0].each_split(b"abc", lambda world: (world.run(hold=["time"]), first(world))[1])
        self.assertEqual((found.baseline, found.different), (b"abc", []))


class Replay(unittest.TestCase):
    """A recording: the server greets; the client logs in; the client asks; the server answers with three lines."""
    RECORDING = [[["s", b"hello\n".hex()], ["c", b"login pid=4711\n".hex()], ["s", b"welcome\n".hex()],
                  ["c", b"list\n".hex()], ["s", b"one\ntwo\n".hex()], ["s", b"three\n".hex()]]]

    def test_the_server_says_what_it_said_after_as_many_requests_whatever_they_say(self):
        world = determino.World()
        server = determino.Replayed(world, 7000, self.RECORDING, determino.lines)
        self.assertEqual(server.exchanges, [(0, [b"hello\n"]), (1, [b"welcome\n"]), (1, [b"one\n", b"two\n", b"three\n"])])
        self.assertEqual((server.exchange_containing("login"), server.exchange_containing(b"list")), (1, 2))
        mine, theirs = connected(world, server)
        self.assertEqual(mine.read(), b"hello\n")
        mine.write(b"login pid")           # half a request: no answer yet
        world.run(hold=["time"])
        with self.assertRaises(determino.NotReached):
            mine.read()
        mine.write(b"=9\nlist\n")          # the rest, and the next request with it
        world.run(hold=["time"])
        self.assertEqual(mine.read(), b"welcome\none\ntwo\nthree\n")

    def test_the_names_before_0_109(self):
        server = determino.Replayed(determino.World(), 7000, self.RECORDING, determino.lines)
        with self.assertRaisesRegex(AttributeError, "it is named 'exchange_containing' since 0.109"):
            server.turn_asking("login")
        server.keep_back_from = 2
        self.assertEqual((server.hold_from, server.keep_back_from), (2, 2))
        self.assertIs(determino.kept, determino.cached)

    def test_the_script_lets_the_answers_of_later_turns_go_one_by_one(self):
        world = determino.World()
        server = determino.Replayed(world, 7000, self.RECORDING, determino.lines)
        server.hold_from = 2
        mine, theirs = connected(world, server)
        mine.write(b"login\nlist\n")
        world.run(hold=["time"])
        self.assertEqual(mine.read(), b"hello\nwelcome\n")
        theirs.release(2)
        world.run(hold=["time"])
        self.assertEqual(mine.read(), b"one\ntwo\n")
        theirs.release()
        world.run(hold=["time"])
        self.assertEqual(mine.read(), b"three\n")

    def test_a_recording_has_what_a_real_client_and_server_said_in_order(self):
        import json, os, socket, tempfile, threading, time
        from determino._replayed import record
        real = socket.create_server(("127.0.0.1", 0))

        def serve():
            peer = real.accept()[0]
            peer.sendall(b"hello\n")
            while data := peer.recv(100):
                peer.sendall(data.upper())
            peer.close()

        threading.Thread(target=serve, daemon=True).start()
        with socket.socket() as probe:
            probe.bind(("127.0.0.1", 0))
            port = probe.getsockname()[1]
        path = os.path.join(tempfile.mkdtemp(), "recording.json")
        threading.Thread(target=record, args=[port, real.getsockname()[1], path], daemon=True).start()
        for _ in range(100):
            try:
                client = socket.create_connection(("127.0.0.1", port))
                break
            except ConnectionRefusedError:
                time.sleep(0.02)
        self.assertEqual(client.recv(100), b"hello\n")
        client.sendall(b"list\n")
        self.assertEqual(client.recv(100), b"LIST\n")
        client.close()
        for _ in range(100):
            if os.path.exists(path):
                break
            time.sleep(0.02)
        with open(path) as f:
            self.assertEqual(json.load(f), [[["s", b"hello\n".hex()], ["c", b"list\n".hex()], ["s", b"LIST\n".hex()]]])
        self.assertEqual(os.listdir(os.path.dirname(path)), ["recording.json"])

    def test_a_recording_is_whole_whenever_its_file_is_read(self):
        import json, os, socket, tempfile, threading, unittest.mock
        from determino import _replayed
        with socket.create_server(("127.0.0.1", 0)) as real, socket.create_server(("127.0.0.1", 0)) as probe:
            port = probe.getsockname()[1]
            probe.close()
            path, seen = os.path.join(tempfile.mkdtemp(), "recording.json"), []
            begun = json.dump

            def slowly(what, f):
                f.write("[")
                f.flush()
                seen.append(os.path.exists(path))
                f.seek(0)
                begun(what, f)

            with unittest.mock.patch.object(_replayed.json, "dump", slowly):
                threading.Thread(target=_replayed.record, args=[port, real.getsockname()[1], path], daemon=True).start()
                for _ in range(500):
                    try:
                        socket.create_connection(("127.0.0.1", port)).close()
                        break
                    except ConnectionRefusedError:
                        time.sleep(0.02)
                real.accept()[0].close()
                for _ in range(500):
                    if os.path.exists(path):
                        break
                    time.sleep(0.02)
        self.assertEqual(seen, [False])

    def test_a_machines_clock_goes_on_as_time_passes_so_that_a_server_can_expire_what_it_keeps(self):
        world = determino.World()
        server = determino.Server(world, 6379)
        began = server.machine.monotonic_time
        world.advance_time(2.5)
        self.assertAlmostEqual(server.machine.monotonic_time - began, 2.5)
        server.machine.shift_clock(3600)     # The wall clock is another one.
        self.assertAlmostEqual(server.machine.monotonic_time - began, 2.5)

    def test_mysql_packets_end_where_their_length_says(self):
        one, two = b"\x03\x00\x00\x00abc", b"\x01\x00\x00\x01x"
        self.assertEqual(determino.mysql_packets(one + two + b"\x05\x00\x00\x02ab"), ([one, two], b"\x05\x00\x00\x02ab"))


if __name__ == "__main__":
    unittest.main()

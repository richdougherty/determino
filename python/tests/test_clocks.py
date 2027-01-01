"""Clocks of machines, what waits for them, and time that goes by."""
import datetime
import os
import tempfile
import unittest

import support

import determino

NAP = "now r0\nadd r0 {}\nuntil r0\nprint awake\n"


def naps(*nanoseconds):
    world = determino.World()
    machines = [world.toy(NAP.format(n)) for n in nanoseconds]
    world.run(hold="time")
    return world, machines


class Clocks(unittest.TestCase):
    def test_each_machine_has_its_own(self):
        world, (a, b) = naps(5_000, 5_000)
        before = b.clock
        a.advance_clock(1)
        self.assertEqual(b.clock, before)
        self.assertEqual(a.console, "", "no thread runs")
        self.assertEqual([(e.machine, e.seconds) for e in world.pending_events()], [(b, 5e-6)], "of a it is due already")
        with self.assertRaisesRegex(ValueError, "never goes back"):
            a.advance_clock(-1)

    def test_the_wall_clock_alone_can_be_shifted_and_set(self):
        world, (a,) = naps(5_000)
        monotonic = a.clock.monotonic
        a.shift_wall_clock(-60)
        self.assertAlmostEqual(a.clock.wall_clock, 1767225600 - 60, places=3)
        zone = datetime.timezone(datetime.timedelta(hours=13))
        for time in "2028-02-29T10:59:50Z", datetime.datetime(2028, 2, 29, 23, 59, 50, tzinfo=zone):
            a.set_wall_clock("1999-12-31T23:59:59.5Z")
            self.assertEqual(a.clock.wall_clock, 946684799.5)
            a.set_wall_clock(time)
            self.assertEqual(a.clock.wall_clock, 1835434790)
        self.assertEqual(a.clock.monotonic, monotonic)
        with self.assertRaisesRegex(ValueError, "no time zone"):
            a.set_wall_clock(datetime.datetime(2028, 2, 29))
        with self.assertRaises(ValueError):
            a.set_wall_clock("tomorrow")

    def test_a_clock_that_drifts_gains_on_another(self):
        world, (a, b) = naps(10**10, 10**10)
        start = a.clock.monotonic, b.clock.monotonic
        world.advance_time(1, drift={a: 100})
        self.assertAlmostEqual(a.clock.monotonic - start[0], 1.0001, places=8)
        self.assertAlmostEqual(b.clock.monotonic - start[1], 1, places=8)
        with self.assertRaises(ValueError):
            world.advance_time(1, drift={a: -1_000_000})

    def test_time_with_drift_is_replayed_from_a_saved_run(self):
        world = determino.World()
        world.history = True
        a, b = world.toy(NAP.format(10**9)), world.java(support.CLASSES, "SpinsOn", pace=1000)
        world.run(max_steps=200)
        ended = world.advance_time(0.001, drift={a: 250, b: -40})
        self.assertEqual(ended.reason, "time")
        clocks = [m.clock for m in world.machines]
        with tempfile.TemporaryDirectory() as at:
            world.save(os.path.join(at, "run"))
            loaded = determino.World.load(os.path.join(at, "run"))
        self.assertEqual([m.clock for m in loaded.machines], clocks)
        loaded.reverse_steps(3)
        self.assertNotEqual([m.clock for m in loaded.machines], clocks)
        loaded.replay_steps(3)
        self.assertEqual([m.clock for m in loaded.machines], clocks)

    def test_the_time_at_the_start(self):
        for start in "2040-01-01T00:00:00Z", datetime.datetime(2040, 1, 1, tzinfo=datetime.timezone.utc):
            _, machine = support.world("SleepsOnce", arguments=["5"], start_time=start, start=False)
            self.assertEqual(machine.clock.wall_clock, 2208988800)


class Pending(unittest.TestCase):
    def test_events_come_in_order_and_time_stops_at_each(self):
        world, (a, b) = naps(3_000, 1_000)
        self.assertEqual([(e.machine, e.seconds, e.kind, e.thread) for e in world.pending_events()],
                         [(b, 1e-6, "thread", b.threads[0]), (a, 3e-6, "thread", a.threads[0])])
        came = []
        while event := world.advance_to_next_event():
            self.assertEqual(event.machine.console, "")
            world.run(hold="time")
            came.append((event.machine, event.machine.console, event.seconds))
        self.assertEqual(came, [(b, "awake\n", 1e-6), (a, "awake\n", 2e-6)])
        self.assertIsNone(world.advance_to_next_event())

    def test_a_copy_goes_its_own_way(self):
        world, (a, b) = naps(3_000, 1_000)
        twin = world.copy()
        world.advance_to_next_event()
        self.assertEqual(len(twin.pending_events()), 2)
        self.assertEqual(twin.pending_events()[0].seconds, 1e-6)

    def test_data_on_its_way_is_pending(self):
        world = determino.World()
        a, b = world.toy("exit\n"), world.toy("exit\n")
        listener = b.scripted_process("b").listen(80)
        caller = a.scripted_process("a")
        caller.connect(80, b, now=False)
        world.run()
        client, server = caller.answer(), listener.accept()
        world.set_latency(a, b, 0.25)
        client.write(b"hello")
        [event] = world.pending_events()
        self.assertEqual((event.kind, event.seconds, event.thread), ("data", 0.25, None))
        self.assertIn('"hello"', str(event))
        world.advance_to_next_event()
        world.run(hold="time")
        self.assertEqual(server.read(), b"hello")


class Passing(unittest.TestCase):
    def test_all_machines_advance_by_the_same_whatever_their_steps_take(self):
        world = determino.World()
        sleeper = world.toy(NAP.format(600_000_000))
        busy_jvm = world.java(support.CLASSES, "Spins", pace=1000)
        start = [m.clock.monotonic for m in world.machines]
        ended = world.advance_time(0.01)
        self.assertIn(ended.reason, ("idle", "time"))
        for m, before in zip(world.machines, start):
            self.assertAlmostEqual(m.clock.monotonic - before, 0.01, places=9)
        # Some JDKs take more steps to get there.
        if ended.reason == "idle":
            self.assertRegex(busy_jvm.console, r"^\d+\r?\n$")
        self.assertEqual(sleeper.console, "")

    def test_a_thread_that_never_rests_ends_it_as_time(self):
        world, machine = support.world("SpinsOn", pace=1000)
        start = machine.clock.monotonic
        ended = world.advance_time(0.002)
        self.assertEqual((ended.reason, ended.seconds), ("time", 0.002))
        self.assertAlmostEqual(machine.clock.monotonic - start, 0.002, places=9)


class DelayedReplies(unittest.TestCase):
    def played(self, delay):
        world = determino.World()

        def answers(connection, data):
            connection.send(b"late\n", delay=delay)
            connection.send(b"now\n")
        server = determino.Server(world, 80)
        server.on_data = answers
        client = world.connect_client(80, server.machine)
        client.socket.write(b"?")
        return world, server, client

    def test_one_is_sent_when_its_time_has_come(self):
        world, server, client = self.played(0.2)
        world.run(hold="time")
        self.assertEqual(client.socket.read(), b"now\n")
        [event] = world.pending_events()
        self.assertEqual((event.machine, event.seconds), (server.machine, 0.2))
        twin = world.copy()
        world.advance_time(0.19)
        with self.assertRaisesRegex(determino.NotReached, "would block"):
            client.socket.read()
        world.advance_time(0.02)
        self.assertEqual(client.socket.read(), b"late\n")
        self.assertEqual(world.pending_events(), [])
        # The copy has its own.
        self.assertEqual(len(twin.pending_events()), 1)
        twin.run()
        self.assertEqual([d for _, d in server.on(twin).connections[0].log][-1], b"late\n")

    def test_one_to_a_closed_connection_is_dropped(self):
        world, server, client = self.played(0.2)
        world.run(hold="time")
        server.connections[0].close()
        world.advance_time(1)
        self.assertEqual(client.socket.read(), b"now\n")

    def test_held_when_it_is_due(self):
        world, server, client = self.played(0.2)
        world.run(hold="time")
        server.connections[0].holding = True
        world.advance_time(1)
        self.assertEqual(server.connections[0].held, [b"late\n"])


if __name__ == "__main__":
    unittest.main()

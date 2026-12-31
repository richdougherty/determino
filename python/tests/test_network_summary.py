"""What each socket holds in a run that is stuck, what became of everything that was sent, and a send that the system refuses."""
import unittest

import support

import determino


def stuck(mode):
    world, machine = support.world("Stuck", arguments=[mode])
    world.observe()
    # A thread of the JDK's own wakes up now and then for ever.
    world.run(max_steps=20_000_000)
    return world, machine


def backlog(kind, refuse=0):
    """Runs the program with its `refuse`th send refused, as if the system's buffer were full."""
    world, machine = support.world("Backlog", arguments=[kind])
    world.observe()
    for i in range(1, refuse + 1):
        sender = world.run(until=determino.text("send")).thread
        if i == refuse:
            assert "EAGAIN" in sender.possible_errors
            sender.fail("EAGAIN")
        else:
            sender.step()
    world.run()
    return support.said(machine).split(), world.network_summary()


class Stuck(unittest.TestCase):
    def test_bytes_that_nobody_asks_for_hold_up_the_writer_at_the_other_end(self):
        world, _ = stuck("unread")
        client = next(s for s in world.sockets() if s.blocked_writers)
        server = next(s for s in world.sockets() if s.recv_buffered)
        self.assertEqual([t.name for t in client.blocked_writers], ["client"])
        self.assertGreater(client.send_pending, 0)
        self.assertEqual((server.local, server.recv_buffer_free, server.has_reader), (client.remote, 0, False))
        self.assertIn("bytes in receive buffer, no reader or selector; receive buffer full", str(world.sockets()))
        self.assertIn(f"has {server.recv_buffered} bytes in receive buffer with no reader or selector", str(world.stop_reason()))
        flow, = world.network_summary().flows
        self.assertEqual((flow.read, flow.unread, flow.in_flight, flow.dropped), (0, server.recv_buffered, client.send_pending, 0))
        self.assertEqual(flow.written, server.recv_buffered + client.send_pending)

    def test_two_ends_that_wait_for_each_other_both_wait_to_read_and_hold_nothing(self):
        world, _ = stuck("both")
        ends = [s for s in world.sockets() if s.remote]
        self.assertEqual(sorted(t.name for s in ends for t in s.blocked_readers), ["client", "main"])
        self.assertEqual([(s.recv_buffered, s.send_pending) for s in ends], [(0, 0), (0, 0)])
        # The JVM calls both threads runnable, so only this says why nothing goes on.
        said = str(world.stop_reason())
        for name in "client", "main":
            self.assertRegex(said, rf'"{name}" blocked in read on \S+ \(from \S+\)')

    def test_a_server_that_nobody_calls_is_blocked_in_accept(self):
        world, _ = support.world("Frames")
        world.run()
        self.assertRegex(str(world.stop_reason()), r'"main" blocked in accept on \S+:7000')

    def test_bytes_that_were_unread_at_a_close_are_lost(self):
        world, machine = stuck("closed")
        summary = world.network_summary()
        self.assertFalse(summary.is_clean)
        flow, = summary.dropped
        self.assertEqual((flow.written, flow.read, flow.dropped), (1000, 400, 600))


class Refused(unittest.TestCase):
    def test_a_program_that_tries_a_refused_datagram_again_loses_none(self):
        said, summary = backlog("right", refuse=2)
        self.assertEqual(said, "number 1 number 2 number 3 number 4 number 5".split())
        self.assertTrue(summary.is_clean, summary)
        self.assertEqual([d.failed for d in summary.datagrams], [0, 1, 0, 0, 0])

    def test_the_summary_shows_that_one_was_never_sent_and_another_twice(self):
        # The results of a batch are taken for the head of the queue.
        self.assertTrue(backlog("wrong")[1].is_clean)
        said, summary = backlog("wrong", refuse=2)
        self.assertEqual(said, "number 1 number 3 number 4 number 5 number 5".split())
        self.assertEqual([d.data for d in summary.never_sent], [b"number 2"])
        self.assertEqual([d.data for d in summary.resent], [b"number 5"])
        self.assertIn("failed and never sent: 1", str(summary))

    def test_a_blocking_socket_is_never_told_to_come_back(self):
        world, _ = support.world("Stuck", arguments=["closed"])
        writer = world.run(until=determino.writes_socket(7000)).thread
        self.assertNotIn("EAGAIN", writer.possible_errors)
        with self.assertRaisesRegex(ValueError, "cannot happen now") as e:
            writer.fail("EAGAIN")
        self.assertLess(len(str(e.exception)), 300, "not all of the data")

    def test_a_datagram_that_the_network_loses_is_not_received(self):
        world, _ = support.world("Backlog", arguments=["right"])
        world.observe()
        world.lossy = True
        world.run(until=determino.text("send"), hold=["network"]).thread.step()
        lose = next(s for s in world.possible_steps() if s.startswith("lose "))
        world.step(lose)
        world.run()
        self.assertEqual([d.data for d in world.network_summary().undelivered], [b"number 1"])

    def test_a_write_that_a_script_cuts_short_is_in_the_traffic(self):
        world, _ = support.world("Stuck", arguments=["closed"])
        world.observe()
        world.run(until=determino.writes_socket(7000)).thread.short_io(300)
        self.assertEqual([len(t.data) for t in world.traffic()], [300])


if __name__ == "__main__":
    unittest.main()

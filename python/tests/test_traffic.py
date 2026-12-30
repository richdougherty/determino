"""What threads read from connections and wrote to them, and points before a read or a write of a socket."""
import unittest

import support

import determino
from determino import reads_socket, writes_socket
from determino._points import as_point, typed
from determino.debugger import Debugger


def asks():
    world = determino.World()
    server = determino.Server(world, 7000)
    server.on_data = lambda connection, data: connection.send(b"here\n")
    program = world.java(support.CLASSES, "AsksLater", arguments=[server.machine.address, "7000"])
    return world, server, program


class Sockets(unittest.TestCase):
    def test_an_observed_world_notes_who_read_and_wrote_which_bytes_of_which_connection(self):
        world, server, program = asks()
        self.assertEqual(world.traffic(), [])
        world.observe()
        world.run()
        traffic = world.traffic()
        self.assertEqual([(t.thread[:2], t.sent, t.data) for t in traffic],
                         [((1, 0), True, b"ask\n"), ((0, 0), False, b"ask\n"), ((0, 0), True, b"here\n"), ((1, 0), False, b"here\n")])
        # Both ends of the one connection, each from its side, and the steps in their order.
        asked, heard = traffic[0], traffic[1]
        self.assertEqual((asked.local, asked.remote), (heard.remote, heard.local))
        self.assertTrue(asked.remote.endswith(":7000"), asked.remote)
        self.assertEqual(sorted(t.step for t in traffic), [t.step for t in traffic])
        self.assertRegex(asked.shown, r'"main" at AsksLater\.main:10, step \d+$')
        self.assertRegex(str(asked), r"^\S+:\d+ -> \S+:7000 b'ask\\n'  1/0/0 \"main\" at AsksLater.main:10, step \d+$")
        self.assertEqual(world.traffic(7000), traffic)
        self.assertEqual(world.traffic(7001), [])
        # A copy has what was noted, and notes on by itself.
        self.assertEqual(world.copy().traffic(), traffic)

    def test_a_thread_stops_before_it_reads_from_a_connection_or_writes_to_one(self):
        world, server, program = asks()
        main = world.run(until=writes_socket(7000)).thread
        self.assertEqual((main.name, main.calls[-2].method, main.calls[-2].line), ("main", "main", 10))
        self.assertFalse(server.connections and server.connections[0].log)
        self.assertEqual(world.copy().run(until="writes socket 7001").reason, "idle")
        main = world.run(until=reads_socket()).thread
        self.assertEqual((main.name, main.calls[-2].line), ("main", 12))
        self.assertEqual(server.connections[0].log[0], ("in", b"ask\n"))

    def test_the_points_are_written_as_text_and_the_debugger_lists_the_traffic(self):
        for text in ("reads socket", "writes socket", "writes socket 7000"):
            self.assertEqual(typed(as_point(text)), text)
        self.assertEqual(as_point("reads socket :7000"), reads_socket(7000))
        world, server, program = asks()
        said = []
        d = Debugger(world, None, said.append)
        self.assertEqual(d.points_in("writes socket 7000 reads socket".split()), ["writes socket 7000", "reads socket"])
        d.command("traffic")
        self.assertEqual(said, ["no bytes read from or written to a connection"])
        d.command("break reads socket")
        d.command("go")
        del said[:]
        d.command("traffic 7000")
        self.assertEqual(len(said), 3, said)
        self.assertRegex(said[0], r"-> \S+:7000 b'ask\\n'  1/0/0 \"main\" at AsksLater.main:10, step \d+$")
        d.command("traffic 7000 1")
        self.assertEqual(said[3:], said[2:3])
        # The help of one command, by its name or its short form, and `next` for `line`.
        del said[:]
        d.command("help traffic")
        d.command("help next")
        self.assertRegex(said[0], r"^  traffic \[PORT \[COUNT\]\] what threads read.*\n +stood: of all connections")
        self.assertRegex(said[1], r"^  line \(n, next\) \[all\] ")
        d.command("help nothing")
        self.assertEqual(said[2], "no command 'nothing'; `help` lists them all")


if __name__ == "__main__":
    unittest.main()

"""A UDP program that the script plays (`determino.DatagramPeer`), and datagrams in another's name (`World.inject_datagram`)."""
import unittest

import support  # noqa: F401

import determino


class Echo(determino.DatagramPeer):
    def __init__(self, *arguments, **more):
        super().__init__(*arguments, **more)
        self.on_datagram = self.answers

    def answers(self, data, sender):
        self.send(data.upper(), sender)


def two(world):
    """An echo, and a scripted client's socket on port 5000."""
    echo = Echo(world, 5353)
    machine = world.machine("client")
    return echo, machine, machine.scripted_process("client").datagram_socket(5000)


class Datagrams(unittest.TestCase):
    def test_a_peer_gets_datagrams_and_answers(self):
        world = determino.World()
        echo, machine, mine = two(world)
        self.assertEqual(mine.send_to(b"a\x00\xff", echo.address), 3)
        world.run(hold=["time"])
        self.assertEqual(mine.receive_from(), (b"A\x00\xff", echo.address))
        self.assertEqual(echo.log, [("in", b"a\x00\xff", (machine.address, 5000)), ("out", b"A\x00\xff", (machine.address, 5000))])
        # With nothing there it isn't left standing in the call: it can do something else.
        with self.assertRaises(determino.NotReached):
            mine.receive_from()
        self.assertEqual(world.possible_steps(), [])

    def test_a_datagram_in_another_s_name(self):
        world = determino.World()
        echo, machine, mine = two(world)
        world.inject_datagram(b"x", echo.address, (machine.address, 5000))
        world.inject_datagram("from nowhere", ("203.0.113.9", 53), (machine.address, 5000))
        self.assertEqual(len([s for s in world.possible_steps() if s.startswith("deliver")]), 2)
        world.run(hold=["time"])
        self.assertEqual([mine.receive_from() for _ in range(2)], [(b"x", echo.address), (b"from nowhere", ("203.0.113.9", 53))])
        self.assertEqual(echo.log, [])

    def test_one_that_was_sent_before_is_repeated_later(self):
        world = determino.World()
        echo, machine, mine = two(world)
        mine.send_to(b"pay", echo.address)
        world.run(hold=["time"])
        (_, data, sender), _ = echo.log
        world.inject_datagram(data, sender, echo.address)
        world.run(hold=["time"])
        self.assertEqual([d for way, d, _ in echo.log if way == "in"], [b"pay", b"pay"])

    def test_the_script_chooses_the_order_of_arrival(self):
        world = determino.World()
        echo, machine, mine = two(world)
        mine.send_to(b"1", echo.address)
        mine.send_to(b"2", echo.address)
        first, second = [s for s in world.possible_steps() if s.startswith("deliver")]
        world.step(second)
        world.step(first)
        world.run(hold=["time"])
        self.assertEqual([d for way, d, _ in echo.log if way == "in"], [b"2", b"1"])

    def test_a_copy_of_the_world_has_a_peer_of_its_own(self):
        world = determino.World()
        echo, machine, mine = two(world)
        mine.send_to(b"a", echo.address)
        copy = world.copy()
        copy.run(hold=["time"])
        self.assertEqual(echo.log, [])
        self.assertEqual(len(echo.on(copy).log), 2)
        world.run(hold=["time"])
        self.assertEqual(len(echo.log), 2)

    def test_an_answer_to_nobody_doesn_t_stop_the_peer(self):
        world = determino.World()
        echo, machine, mine = two(world)
        world.inject_datagram(b"a", (machine.address, 9), echo.address)
        world.run(hold=["time"])
        mine.send_to(b"b", echo.address)
        world.run(hold=["time"])
        self.assertEqual(mine.receive_from()[0], b"B")

    def test_addresses_that_make_no_sense_are_refused(self):
        world = determino.World()
        echo, machine, mine = two(world)
        with self.assertRaisesRegex(ValueError, "no machine has the address 203.0.113.9"):
            world.inject_datagram(b"x", echo.address, ("203.0.113.9", 1))
        with self.assertRaisesRegex(ValueError, "is not an IPv4 address"):
            mine.send_to(b"x", ("client", 1))
        with self.assertRaises(OSError):
            machine.scripted_process("another").datagram_socket(5000)


if __name__ == "__main__":
    unittest.main()

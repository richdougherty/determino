"""The script as the client of a server under test (`World.connect_client`)."""

import unittest

import support

import determino


class TheClient(unittest.TestCase):
    def talks(self):
        world, _ = support.world("Talks")
        world.run()
        return world.connect_client(7000)

    def test_it_asks_and_gets_what_came_back(self):
        client = self.talks()
        self.assertEqual(client.request(), b"hello\n")
        self.assertEqual(client.request("size é\n"), b"6\n")
        self.assertEqual(client.request(b"size 1\nsize"), b"6\n")
        self.assertEqual(client.request(b" 12\n"), b"7\n")
        self.assertEqual((client.request(), client.ended), (b"", None))
        # From one moment, one request in each of two copies; the world itself does not move.
        copies = [client.on(client.world.copy()) for _ in range(2)]
        self.assertEqual([c.request(words) for c, words in zip(copies, (b"size\n", b"bye\n"))], [b"4\n", b"bye\n"])
        self.assertEqual([c.ended for c in copies], [None, "closed"])
        self.assertEqual((copies[1].request(), client.ended), (b"", None))
        # A second client of the same server.
        self.assertEqual(client.world.connect_client(7000).request(b"size\n"), b"hello\n4\n")

    def test_time_stands_still_unless_it_may_go_by(self):
        client = self.talks()
        client.request()
        before = client.world.machines[0].clock.monotonic
        self.assertEqual(client.request(b"wait\n"), b"")
        self.assertEqual(client.world.machines[0].clock.monotonic, before)
        self.assertEqual(client.request(seconds=1), b"")
        self.assertEqual(client.request(b"size\n", seconds=5), b"now\n4\n")

    def test_more_than_the_buffers_hold_goes_through_in_both_directions(self):
        client = self.talks()
        client.request()
        self.assertEqual(len(client.request(b"send 9000000\n")), 9_000_000)
        self.assertEqual(client.request(b"size " + b"x" * 4_500_000 + b"\n"), b"4500005\n")

    def test_a_server_that_resets_or_does_not_read_or_does_not_rest_is_told_of(self):
        client = self.talks()
        client.request()
        deaf, spins, resets = (client.on(client.world.copy()) for _ in range(3))
        self.assertEqual((resets.request(b"reset\n"), resets.ended), (b"", "reset"))
        with self.assertRaisesRegex(determino.NotReached, r"^the server does not read: \d+ bytes could not be sent$"):
            deaf.request(b"deaf\n" + b"x" * 8_000_000)
        with self.assertRaisesRegex(determino.NotReached, r"^the server is still busy: .*Talks\.talk"):
            spins.request(b"spin\n", max_steps=1_000_000)

    def test_every_sequence_of_some_messages(self):
        client = self.talks()
        client.request()
        tree = client.each_exchange({"half": b"si", "rest": "ze\n", "bye": lambda its: b"bye\n", "spin": b"spin\n"}, depth=2, max_steps=3_000_000)
        self.assertEqual((tree["half", "rest"].reply, tree["rest", "half"].reply, tree["half", "half"].reply), (b"4\n", b"", b""))
        self.assertEqual((tree["bye"].reply, tree["bye"].ended), (b"bye\n", "closed"))
        self.assertIn("still busy", tree["spin"].unreached)
        # Nothing follows a connection that ended or a server that doesn't rest.
        self.assertEqual({e.path[0] for e in tree if len(e.path) == 2}, {"half", "rest"})
        self.assertEqual(len(tree), 4 + 2 * 4)
        self.assertEqual(str(tree).splitlines()[:3], ["half: b''", "  half: b''", "  rest: b'4\\n'"])
        with self.assertRaises(KeyError):
            tree["bye", "rest"]
        # On from one of them, though the tree keeps no world.
        self.assertEqual(tree.client_after("half").request(b"ze 1\n"), b"6\n")
        self.assertEqual(client.request(b"size\n"), b"4\n")

    def test_a_message_of_which_a_part_was_read_as_another(self):
        client = self.talks()
        client.request()
        tree = client.each_exchange({"one": b"size\n", "two": b"size\nsize\n", "smuggled": b"unknown\nsize 1\nsize 2\n"}, depth=2)
        self.assertEqual({e.path[-1] for e in tree.extra_replies(rb"^\d+$", {"two": 2})}, {"smuggled"})
        self.assertEqual(len(tree.extra_replies(rb"^\d+$", {"two": 2})), 4)

    def test_messages_that_repeat_something_from_the_reply(self):
        client = self.talks()
        client.request()
        tree = client.each_exchange(lambda last: [b"size " + (last.reply.strip() * 3 if last else b"") + b"\n"], depth=3)
        self.assertEqual([e.reply for e in tree], [b"5\n", b"8\n", b"8\n"])
        self.assertEqual(tree.all[1].path, (r"size \n", r"size 555\n"))
        self.assertEqual(tree.client_after(*tree.all[1].path).request(b"size\n"), b"4\n")

    def test_a_tree_that_grows_too_large_says_so(self):
        client = self.talks()
        with self.assertRaisesRegex(ValueError, "more than 5 exchanges"):
            client.each_exchange([b"a\n", b"b\n"], depth=3, most=5)

    def test_a_program_that_has_ended_is_named_when_it_refuses(self):
        world, _ = support.world("NoSuchProgram")
        world.run()
        with self.assertRaisesRegex(ConnectionRefusedError, "a program has ended with status 1; the console's last line: .*NoSuchProgram"):
            world.connect_client(7000)

    def test_where_to_connect_must_be_clear(self):
        world, server = support.world("Talks")
        with self.assertRaisesRegex(ConnectionRefusedError, "the server opened port 7000 only after this"):
            world.copy().connect_client(7000)
        world.run()
        with self.assertRaisesRegex(ConnectionRefusedError, "port 7001 of this machine; open: 7000$"):
            world.copy().connect_client(7001)
        world.machine("other")
        with self.assertRaisesRegex(ValueError, "2 machines; pass machine="):
            world.connect_client(7000)
        self.assertEqual(world.connect_client(7000, server).request(), b"hello\n")


if __name__ == "__main__":
    unittest.main()

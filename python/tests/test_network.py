"""Connections between machines."""
import unittest

from support import CLASSES, said, world

import determino


class Network(unittest.TestCase):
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

    def test_a_datagram_stays_on_its_way_while_the_network_is_held(self):
        for hold, heard, waiting in ([], "got 1 from m1\ngot 2 from m1\n", []), (["network", "time"], "", ["deliver 1", "deliver 2"]):
            w, a = world("Machines", arguments=["datagram"], name="m0")
            w.java(CLASSES, "Machines", arguments=["datagram"], name="m1")
            w.run(hold=hold)
            self.assertEqual(said(a).removesuffix("SocketTimeoutException: Receive timed out\n"), heard)
            self.assertEqual([s for s in w.possible_steps() if s.startswith("deliver ")], waiting)
        # The script delivers one, and the machine hears that one alone.
        w.step("deliver 2")
        w.run(hold=hold)
        self.assertEqual(said(a), "got 2 from m1\n")
        # A run under chaos neither delivers nor loses what is held.
        w, a = world("Machines", arguments=["datagram"], name="m0")
        w.java(CLASSES, "Machines", arguments=["datagram"], name="m1")
        w.lossy = True
        w.run(hold=hold, chaos=1)
        self.assertEqual(said(a), "")
        self.assertEqual([s for s in w.possible_steps() if s.startswith("deliver ")], waiting)

    def test_links_are_cut_and_mended_both_ways(self):
        w, a = world("Echo")
        b = w.java(CLASSES, "Echo")
        before, one_way = w.copy(), w.copy()
        w.disconnect(a, b)
        one_way.step("cut 0/1")
        self.assertFalse(w.state_equals(before) or w.state_equals(one_way))
        one_way.step("cut 1/0")
        self.assertTrue(w.state_equals(one_way))
        w.reconnect(a, b)
        self.assertTrue(w.state_equals(before))

    def test_a_machine_has_ipv6_if_it_is_told_to(self):
        said_first = {}
        for ipv6 in (False, True):
            w, jvm = world("BothKinds", ipv6=ipv6)
            w.run()
            said_first[ipv6] = said(jvm).splitlines()[0]
        self.assertEqual(said_first, {
            False: 'every address of "localhost": [localhost/127.0.0.1]',
            True: 'every address of "localhost": [localhost/127.0.0.1, localhost/0:0:0:0:0:0:0:1]'})

    def test_machines_with_ipv6_find_each_other_by_it(self):
        w, a = world("NearSix", ipv6=True, name="db", arguments=["serves"])
        b = w.java(CLASSES, "NearSix", ipv6=True, arguments=["other.example"])
        self.assertEqual((a.ipv6_address, b.ipv6_address, w.java(CLASSES, "NearSix").ipv6_address), ("fd00::1", "fd00::2", None))
        w.set_addresses("other.example", ["fd00::1", a])
        w.run(until={a.main: determino.text("accept")}, only=[a.main])
        w.run(max_steps=30_000_000)
        self.assertIn("a stream by IPv6: 16 fd00:0:0:0:0:0:0:2 other.example/[fd00:0:0:0:0:0:0:1]:8000", said(b))


if __name__ == "__main__":
    unittest.main()

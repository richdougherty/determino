"""One run for each read and write that a system could cut short (`World.each_short_io`)."""

import unittest

import support
from support import said


class ShortIO(unittest.TestCase):
    def frames(self, *arguments):
        """The program, and a client that has sent it two frames and closed."""
        world, jvm = support.world("Frames", arguments=list(arguments))
        world.run()
        client = jvm.scripted_process("client")
        client.connect(7000, now=False)
        world.run(hold=["time"])
        socket = client.answer()
        socket.write(b"\x04abcd\x02xy")
        socket.close()
        return world

    def outcome(self, world):
        world.run()
        return said(world.machines[0])

    def test_a_program_that_takes_one_read_to_be_enough_is_found(self):
        world = self.frames()
        before = world.where()
        found = world.each_short_io(self.outcome, only=lambda call: call.call == "read")
        self.assertEqual(found.baseline, "abcd\nxy\n")
        reads = [(c.call, c.size, c.location) for c in found.calls if c.call == "read"]
        self.assertEqual(reads, [("read", 4, "Frames.main:15"), ("read", 2, "Frames.main:15")])
        self.assertEqual(len(found.runs), 2)
        self.assertEqual([r.call.size for r in found.different], [4, 2])
        self.assertTrue(found.different[0].outcome.startswith("a...\n"), found.different[0].outcome)
        self.assertRegex(str(found), r"^cut 2 of \d+ reads and writes short, one per run, to 1 byte; 2 differ from the baseline")
        self.assertRegex(str(found.different[0].call), r"^call \d+, read of 4 bytes from [\d.]+:\d+ at Frames\.main:15$")
        self.assertEqual(world.where(), before)

    def test_a_program_that_reads_on_is_not(self):
        found = self.frames("careful").each_short_io(self.outcome)
        self.assertEqual(found.baseline, "abcd\nxy\n")
        self.assertGreaterEqual(len(found.runs), 2)
        self.assertEqual(found.different, [])

    def test_a_call_that_transfers_no_more_than_that_is_not_one_of_them(self):
        world = self.frames()
        found = world.each_short_io(self.outcome, count=2, only=lambda call: call.call == "read")
        self.assertEqual([r.call.size for r in found.runs], [4])
        with self.assertRaisesRegex(ValueError, "at least 1"):
            world.each_short_io(self.outcome, count=0)


if __name__ == "__main__":
    unittest.main()

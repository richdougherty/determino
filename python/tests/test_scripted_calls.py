"""What a scripted process can ask of the kernel, beyond files and connections."""
import unittest

import support  # noqa: F401

import determino


class ScriptedCalls(unittest.TestCase):
    def setUp(self):
        self.world = determino.World()
        self.machine = self.world.machine("m")
        self.process = self.machine.scripted_process("p")

    def mode(self, path):
        directory, name = path.rsplit("/", 1)
        return next(f.mode for f in self.machine.list_files(directory or "/") if f.path == path) & 0o777

    def test_new_files_lack_the_modes_of_the_mask(self):
        p = self.process
        p.open("/tmp/before", "w")
        self.assertEqual(p.umask(0o077), 0o022)
        p.open("/tmp/after", "w")
        p.make_directory("/tmp/inside")
        self.assertEqual([self.mode(f"/tmp/{n}") for n in ("before", "after", "inside")], [0o644, 0o600, 0o700])
        self.assertEqual(p.umask(0o022), 0o077)

    def test_a_file_without_a_name_is_on_no_list(self):
        before = self.machine.files
        file = self.process.memory_file()
        file.write(b"kept")
        file.sync()
        self.assertEqual((file.read(at=0), file.size(), self.machine.files), (b"kept", 4, before))

    def test_attributes_are_kept_beside_a_file(self):
        p = self.process
        p.open("/tmp/f", "w")
        p.set_attribute("/tmp/f", "user.note", b"a\0b")
        self.assertEqual((p.attributes("/tmp/f"), p.get_attribute("/tmp/f", "user.note")), (["user.note"], b"a\0b"))
        p.remove_attribute("/tmp/f", "user.note")
        self.assertEqual(p.attributes("/tmp/f"), [])
        for name in ("user.note", "note"):
            with self.assertRaises(OSError):
                p.get_attribute("/tmp/f", name)

    def test_a_receive_can_leave_what_has_arrived_or_not_wait_for_it(self):
        listener = self.process.listen(80)
        client = self.world.machine("c").scripted_process("c")
        connection = client.connect(80, self.machine, now=False)
        self.world.run(hold=["time"])
        server = listener.accept()
        connection = client.answer()
        with self.assertRaises(determino.NotReached):
            server.receive(9)
        with self.assertRaises(BlockingIOError):
            server.receive(9, wait=False)
        connection.write(b"over")
        self.world.run(hold=["time"])
        self.assertEqual([server.receive(2, peek=True), server.receive(3), server.receive(9, peek=True)], [b"ov", b"ove", b"r"])
        connection.close()
        self.world.run(hold=["time"])
        self.assertEqual([server.receive(wait=False) for _ in range(2)], [b"r", b""])

    def test_a_datagram_can_be_looked_at_before_it_is_taken(self):
        mine = self.process.datagram_socket(5000)
        with self.assertRaises(BlockingIOError):
            mine.receive_from(wait=False)
        sender = self.world.machine("c").scripted_process("c").datagram_socket(6000)
        sender.send_to(b"x", (self.machine.address, 5000))
        self.world.run(hold=["time"])
        self.assertEqual(mine.receive_from(peek=True), mine.receive_from())
        with self.assertRaises(determino.NotReached):
            mine.receive_from(peek=True)


if __name__ == "__main__":
    unittest.main()

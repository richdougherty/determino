"""A debugger on Java's own debugger interface (JDI, as IntelliJ's) has the same session with a real JVM and with determino."""
import os
import pathlib
import re
import socket
import subprocess
import sys
import tempfile
import unittest

from support import GUESTS, environment, is_for_linux, is_for_windows

JDI = GUESTS / "debugged" / "jdi"

#: What determino answers otherwise, by the beginning of the line: on purpose, or because it isn't there yet
#: (docs/reference/debugging-protocol.md).
DIFFERS = {
    # The JVM's own threads aren't there.
    "groups": "[system[main]]",
    "another thread": "false",
}


class TheSameSession(unittest.TestCase):
    maxDiff = None

    @classmethod
    def setUpClass(cls):
        if (is_for_windows(), is_for_linux()) != (sys.platform == "win32", sys.platform == "linux"):
            raise unittest.SkipTest("the JDK of JAVA_HOME doesn't run here")
        at = tempfile.TemporaryDirectory()
        cls.addClassCleanup(at.cleanup)
        cls.at = pathlib.Path(at.name)
        cls.env = {k: v for k, v in environment().items() if k not in ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS")}
        for name in "Driven", "Drive":
            done = subprocess.run([cls.tool("javac"), "-g", "-d", cls.at / name, JDI / f"{name}.java"], capture_output=True, text=True, env=cls.env)
            if done.returncode and "are not supported in -source" in done.stderr:
                raise unittest.SkipTest("the driver needs a JDK 21 or later")
            assert done.returncode == 0, done.stderr

    @staticmethod
    def tool(name):
        return os.path.join(os.environ.get("JAVA_HOME", "/usr"), "bin", name)

    def session(self, *command):
        """What the debugger was told by the program that this starts, which waits for it at a port."""
        with subprocess.Popen([*map(str, command)], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, env=self.env) as program:
            try:
                port = re.search(r"address: (\d+)", program.stdout.readline())[1]
                done = subprocess.run([self.tool("java"), "-cp", self.at / "Drive", "Drive", port], capture_output=True, text=True, env=self.env, timeout=100)
                self.assertEqual((done.returncode, done.stderr), (0, ""), done.stdout[-2000:])
                program.stdout.read()
                return done.stdout.splitlines(), program.wait(timeout=60)
            finally:
                program.kill()

    def test_a_debugger_is_told_the_same_as_by_a_real_jvm(self):
        real, status = self.session(self.tool("java"), "-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=127.0.0.1:0", "-cp", self.at / "Driven", "Driven")
        ours, our_status = self.session(sys.executable, "-m", "determino", "--listen", "0", self.at / "Driven", "Driven")
        wanted = [f"{what}: {DIFFERS[what]}" if (what := line.partition(": ")[0]) in DIFFERS else line for line in real]
        self.assertGreater(len(real), 110)
        self.assertEqual("\n".join(ours), "\n".join(wanted))
        self.assertEqual((status, our_status), (1, 1))


class TheConnection(unittest.TestCase):
    GREETING = b"JDWP-Handshake"

    def comes(self, *sent):
        """Connects, sends this, and gives all that comes until the other side closes, or the connection if it doesn't."""
        s = socket.create_connection(("127.0.0.1", self.port), timeout=30)
        self.addCleanup(s.close)
        s.sendall(b"".join(sent))
        return s

    def packet(self, s):
        head = self.all_of(s, 11)
        return head, self.all_of(s, int.from_bytes(head[:4], "big") - 11)

    def all_of(self, s, size):
        """Windows has no MSG_WAITALL for a socket with a time limit."""
        got = b""
        while len(got) < size:
            more = s.recv(size - len(got))
            self.assertTrue(more, got)
            got += more
        return got

    def test_debuggers_come_one_after_another_and_who_is_none_does_no_harm(self):
        command = [sys.executable, "-m", "determino", "--listen", "0", GUESTS / "classes", "SpinsOn"]
        program = subprocess.Popen(list(map(str, command)), stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        self.addCleanup(program.stdout.close)
        self.addCleanup(program.wait)
        self.addCleanup(program.kill)
        self.port = int(re.search(r"address: (\d+)", program.stdout.readline())[1])
        # One that says nothing and goes, and one of another protocol, get no answer.
        self.comes().close()
        self.assertEqual(self.comes(b"GET / HTTP/1.1").recv(100), b"")
        # A packet shorter than its own head ends the connection.
        bad = self.comes(self.GREETING, bytes([0, 0, 0, 3]) + bytes(9))
        self.assertEqual(self.all_of(bad, 14), self.GREETING)
        self.packet(bad)
        self.assertEqual(bad.recv(100), b"")
        # The program went on when that one had gone. The next one finds it, leaves, and another ends it.
        for last in bytes([1, 6]), bytes([1, 10]) + (7).to_bytes(4, "big"):
            s = self.comes(self.GREETING)
            self.assertEqual(self.all_of(s, 14), self.GREETING)
            _, event = self.packet(s)
            self.assertEqual((event[0], event[5]), (0, 90), "the JVM's beginning, and nothing stands still")
            s.sendall((11 + len(last) - 2).to_bytes(4, "big") + bytes([0, 0, 0, 1, 0]) + last)
            self.assertEqual(self.packet(s), (bytes([0, 0, 0, 11, 0, 0, 0, 1, 128, 0, 0]), b""))
            s.close()
        self.assertEqual(program.wait(timeout=60), 7)


if __name__ == "__main__":
    unittest.main()

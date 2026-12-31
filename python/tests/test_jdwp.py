"""A debugger on Java's own debugger interface (JDI, as IntelliJ's) has the same session with a real JVM and with determino."""
import os
import pathlib
import re
import subprocess
import sys
import tempfile
import unittest

from support import GUESTS, environment, is_for_linux, is_for_windows

JDI = GUESTS / "debugged" / "jdi"

#: What determino answers otherwise, by the beginning of the line: on purpose, or because it isn't there yet
#: (docs/reference/debugging-protocol.md).
DIFFERS = {
    "capability canForceEarlyReturn": "false",
    "capability canGetConstantPool": "false",
    "capability canPopFrames": "false",
    "capability canRedefineClasses": "false",
    "capability canRequestMonitorEvents": "false",
    "constant pool": "! UnsupportedOperationException",
    "redefine": "! UnsupportedOperationException",
    "pop": "! UnsupportedOperationException",
    "method entry": "! UnsupportedOperationException",
    "monitor contended": "! UnsupportedOperationException",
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


if __name__ == "__main__":
    unittest.main()

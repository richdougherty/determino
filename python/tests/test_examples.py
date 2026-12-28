"""The examples do what they say."""
import subprocess
import sys
import unittest

from support import ROOT, environment

EXAMPLES = ROOT / "examples"


class JdkFaults(unittest.TestCase):
    """Each script under jdk-faults prints the same as the last time that somebody read it."""

    def test_all(self):
        for script in sorted(EXAMPLES.glob("jdk-faults/*/run.py")):
            with self.subTest(script.parent.name):
                out = subprocess.run([sys.executable, script], capture_output=True, env=environment())
                self.assertEqual(out.stderr, b"")
                # On Windows both the program and Python end lines with a carriage return.
                self.assertEqual(out.stdout.decode().replace("\r", ""), (script.parent / "expected").read_text(encoding="utf-8"))


class Concurrency(unittest.TestCase):
    def test_all(self):
        """Each faulty one goes wrong as it did, and the right one beside it doesn't."""
        script = EXAMPLES / "concurrency" / "run.py"
        out = subprocess.run([sys.executable, script], capture_output=True, text=True, env=environment())
        wrong = [line for line in out.stdout.splitlines() if not line.startswith("ok ")]
        self.assertEqual((wrong, out.returncode), ([], 0), out.stderr)


if __name__ == "__main__":
    unittest.main()

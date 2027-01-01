"""The VS Code extension's own code, with a stand-in for the editor and the real adapter."""
import json
import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

from support import GUESTS, ROOT, environment

NODE = shutil.which("node")


class Extension(unittest.TestCase):
    @unittest.skipIf(NODE is None, "needs Node.js")
    def test_the_view_its_buttons_and_the_commands(self):
        debugged = GUESTS / "debugged"
        launch = {"type": "determino", "mainClass": "shop.Kitchen", "classPath": [str(debugged / "files")],
                  "sourcePaths": [str(debugged)], "memory": "arm"}
        with tempfile.TemporaryDirectory() as there:
            saved = pathlib.Path(there, "kitchen.determino")
            stand_in = pathlib.Path(__file__).with_name("vscode_stand_in.js")
            run = subprocess.run([NODE, stand_in, ROOT / "editors" / "vscode", sys.executable, json.dumps(launch), saved],
                                 env=environment(), stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=300)
            said = run.stdout.decode(errors="replace")
            self.assertEqual((run.returncode, said.split()), (0, ["done"]), said)
            self.assertTrue(saved.stat().st_size)


if __name__ == "__main__":
    unittest.main()

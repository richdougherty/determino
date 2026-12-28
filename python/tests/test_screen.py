"""The debugger on one screen: what is seen after which keys. The terminal itself is only in the last test."""
import os
import pathlib
import select
import subprocess
import sys
import time
import unittest

HERE = pathlib.Path(__file__).parent
sys.path.insert(0, str(HERE.parent))

from determino.client import Client  # noqa: E402
from determino.screen import Screen  # noqa: E402

DEBUGGED = HERE.parent.parent / "guests" / "debugged"


class Keys(unittest.TestCase):
    def screen(self, main="shop.Till", **launch):
        client = Client()
        self.addCleanup(client.close)
        self.it = Screen(client, mainClass=main, classPath=str(DEBUGGED / "files"), sourcePaths=[str(DEBUGGED)], **launch)

    def after(self, *keys):
        """Keys, or whole commands that begin with a colon."""
        for k in keys:
            for one in [*k, "enter"] if k.startswith(":") else [k]:
                self.it.key(one)
            self.it.waits()
        drawn = self.it.draws(140, 50)
        self.assertEqual({(len(drawn), sum(len(w) for w, _ in line)) for line in drawn}, {(50, 140)})
        return "\n".join("".join(w for w, _ in line) for line in drawn)

    def test_it_begins_at_main_and_steps(self):
        self.screen()
        self.assertRegex(self.after(), r"▶  29 +opened\+\+;.*")
        self.assertRegex(self.after("n"), r"▶  30 ")
        self.assertIn("opened = 1", self.after())
        self.assertIn("▶ shop.Till.pay:14", self.after("n", "n", "s"))
        self.assertIn('who = "main"', self.after())
        self.assertRegex(self.after("u"), r"▶  32 ")
        self.assertRegex(self.after("d", "N"), r"▶  32 ")

    def test_breakpoints_forwards_and_back(self):
        self.screen()
        self.after("s")
        [self.it.key("up") for _ in range(30 - 15)]
        self.assertRegex(self.after("b"), r"● +15 ")
        self.assertIn("before = 0", self.after("c"))
        self.assertIn("before = 1", self.after("c", "c"))
        self.assertIn("before = 0", self.after("C"))
        # Without it the program goes on to its exception.
        self.assertRegex(self.after("b", "c"), r"▶  40 ")
        self.assertIn("negative: -1", self.after())
        self.assertIn("The program has ended", self.after("c"))

    def test_a_command_and_a_field(self):
        self.screen()
        self.assertIn("in memory  0", self.after(":views shop.Till.opened"))
        self.assertIn("no local variable", self.after(":print nothing"))
        self.assertIn("before each write of: shop.Till.opened", self.after(":break shop.Till.opened"))
        self.assertRegex(self.after("c"), r"data breakpoint")

    def test_a_local_and_a_field_get_other_values(self):
        self.screen()
        self.after("n", "n", "n", "s")
        self.assertIn('who = "nobody"', self.after(':set who = "nobody"'))
        self.assertIn("amount = 7", self.after(":set amount = 7"))
        self.assertIn("1000", self.after(":set this.balance = 1000"))
        self.assertIn("before = 1000", self.after("n"))
        self.assertIn("coins[1]", self.after(":set this.coins[1] = 50", ":print this.coins"))
        self.assertIn("[1, 50, 5]", self.after())
        for wrong, why in {"amount = 3000000000": "amount is int, and can't be 3000000000", "amount = true": "can't be true",
                           "who = 3": "who is java.lang.String, and can't be 3", "this.names = this": "can't be one of shop.Till",
                           "this.coins[3] = 1": "nothing is there: 3", "nothing = 1": "is not a local"}.items():
            self.assertIn(why, self.after(f":set {wrong}"), wrong)
        self.assertIn("1000", self.after(":print this.balance"))

    def test_a_field_that_threads_have_differently_is_shown(self):
        self.screen("Waits", memory="x86", args="spins")
        # Its store waits in the processor's buffer: only for a volatile one it wouldn't.
        self.assertIn("all fields here the same for all", self.after())
        self.assertRegex(self.after("m"), r"ready = 0 *\n(.|\n)*main: 0")

    def test_a_program_that_goes_on_is_paused(self):
        self.screen("Waits", args="spins")
        self.it.key("c")
        self.assertIn("p pause", "".join(w for w, _ in self.it.draws(100, 30)[-1]))
        self.it.key("p")
        self.assertIn("Waits.main:17", self.after())

    @unittest.skipIf(sys.platform == "win32", "Windows has no such terminals")
    def test_on_a_terminal(self):
        import pty
        terminal, its = pty.openpty()
        program = subprocess.Popen([sys.executable, "-m", "determino", "--screen", "--source", str(DEBUGGED),
                                    str(DEBUGGED / "files"), "shop.Till"], stdin=its, stdout=its, stderr=its,
                                   env={**os.environ, "TERM": "xterm", "COLUMNS": "120", "LINES": "40",
                                        "PYTHONPATH": str(HERE.parent)})
        os.close(its)
        said, until = b"", time.monotonic() + 60
        while b"opened++" not in said and time.monotonic() < until:
            if select.select([terminal], [], [], 1)[0]:
                said += os.read(terminal, 65536)
        self.assertIn(b"opened++", said)
        os.write(terminal, b"q")
        try:
            while os.read(terminal, 65536):
                pass
        except OSError:  # So Linux says that nobody is there any more.
            pass
        os.close(terminal)
        self.assertEqual(program.wait(), 0)


if __name__ == "__main__":
    unittest.main()

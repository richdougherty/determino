"""The examples do what they say."""
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

from support import ROOT, environment, is_for_linux, is_for_windows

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


#: The one that waits looks only once whether there is a loaf.
BAKERY = """
public class Doors {
    static int loaves;

    static synchronized void eat() {
        try {
            if (loaves == 0) Doors.class.wait();
        } catch (InterruptedException e) {
            return;
        }
        loaves--;
    }

    static synchronized void bake() {
        loaves++;
        Doors.class.notify();
    }

    public static void main(String[] args) throws InterruptedException {
        Thread ann = new Thread(Doors::eat, "ann"), bob = new Thread(Doors::eat, "bob"), baker = new Thread(Doors::bake, "baker");
        for (Thread t : new Thread[] {ann, bob, baker}) t.start();
        for (Thread t : new Thread[] {ann, bob, baker}) t.join();
        System.out.println("loaves " + loaves);
    }
}
"""

#: Each thread writes its name when it is in.
DOORS = """
import java.util.concurrent.atomic.AtomicReference;

public class Doors {
    static final AtomicReference<String> names = new AtomicReference<>("");
    static String inside = "";

    static synchronized void enter() {
        inside += " " + Thread.currentThread().getName();
    }

    static void visit() {
        String before = names.get();
        while (!names.compareAndSet(before, before + " " + Thread.currentThread().getName())) before = names.get();
        enter();
    }

    public static void main(String[] args) throws InterruptedException {
        Thread ann = new Thread(Doors::visit, "ann"), bob = new Thread(Doors::visit, "bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        System.out.println("names" + names + ", inside" + inside);
    }
}
"""

SCRIPT = """
import sys
sys.path.insert(0, {folder!r})
import breakpoints, determino
from schedule import Schedule
world = determino.World()
world.java({at!r}, "Doors")
{steps}
print(schedule)
schedule.done()
open({at!r} + "/Replay.java", "w", encoding="utf-8").write(breakpoints.write(schedule))
"""


class ExportSchedule(unittest.TestCase):
    """A schedule written for a JVM without determino shows the bug there, and doesn't when it is fixed."""

    @classmethod
    def setUpClass(cls):
        if (is_for_windows(), is_for_linux()) != (sys.platform == "win32", sys.platform == "linux"):
            raise unittest.SkipTest("the JDK of JAVA_HOME doesn't run here")
        at = tempfile.TemporaryDirectory()
        cls.addClassCleanup(at.cleanup)
        cls.at = pathlib.Path(at.name)
        cls.java = EXAMPLES / "export-schedule" / "java"
        out = subprocess.run([sys.executable, EXAMPLES / "export-schedule" / "run.py", cls.at], capture_output=True, text=True, env=environment())
        assert out.returncode == 0, out.stderr
        cls.printed = out.stdout

    def tool(self, name, *arguments):
        done = subprocess.run([os.path.join(os.environ.get("JAVA_HOME", "/usr"), "bin", name), *map(str, arguments)], capture_output=True, text=True)
        return done.returncode, done.stdout + done.stderr

    def compiled(self, to, sources, *class_path):
        status, said = self.tool("javac", "-g", "-cp", os.pathsep.join(map(str, class_path)) or ".", "-d", to, *sources)
        self.assertEqual((status, said), (0, ""))

    def fix(self, till):
        """Gives the program its lock."""
        text = till.read_text(encoding="utf-8")
        till.write_text(text.replace("static void sell", "static synchronized void sell"), encoding="utf-8")

    def replayed(self, name, program, steps, step, printed):
        """The program steered so has this step, and prints this on a real JVM as well."""
        at = self.at / name
        at.mkdir()
        (at / "Doors.java").write_text(program, encoding="utf-8")
        self.compiled(at, [at / "Doors.java"])
        script = SCRIPT.format(folder=str(EXAMPLES / "export-schedule"), at=str(at), steps=steps)
        out = subprocess.run([sys.executable, "-c", script], capture_output=True, text=True, env=environment())
        self.assertIn(step, out.stdout, out.stderr)
        status, said = self.tool("java", at / "Replay.java", at)
        self.assertEqual((status, printed in said), (0, True), said)

    def test_breakpoints_show_each_bug(self):
        for program, wrong in [("Till", "balance 10"), ("Counter", "count 3"), ("Price", "price 10"), ("Transfer", "it did not end")]:
            status, said = self.tool("java", "-Dreplay.seconds=3", self.at / program / "Replay.java", self.at / "classes")
            self.assertEqual((status, wrong in said, "the same as recorded" in said), (0, True, True), said)

    def test_breakpoints_say_which_step_a_fix_makes_impossible(self):
        till = shutil.copytree(self.java / "shop", self.at / "breakpoints-source") / "Till.java"
        self.fix(till)
        self.compiled(self.at / "breakpoints", [till])
        status, said = self.tool("java", "-Dreplay.seconds=2", self.at / "Till" / "Replay.java", self.at / "breakpoints")
        self.assertEqual((status, "balance 15" in said, "not reached: " in said), (2, True, True), said)

    def test_breakpoints_count_how_often_a_thread_comes_to_a_place(self):
        """ann held at her second store in one step is the same as in two."""
        text = (self.at / "Counter" / "Replay.java").read_text(encoding="utf-8")
        go = [line for line in text.splitlines() if "new Step(Kind.GO, " in line]
        self.assertEqual(len(go), 2)
        at = self.at / "second"
        at.mkdir()
        (at / "Replay.java").write_text(text.replace("\n".join([go[0], "        // 2. ann goes on to shop.Counter.visit:9, in the middle of the line (bytecode 12)", go[1]]),
                                                     go[0].replace(", 1)", ", 2)")), encoding="utf-8")
        status, said = self.tool("java", at / "Replay.java", self.at / "classes")
        self.assertEqual(((at / "Replay.java").read_text(encoding="utf-8").count("Kind.GO, "), status, "count 3" in said), (1, 0, True), said)

    def test_a_thread_is_held_before_the_call_where_a_debugger_cannot_stop_it(self):
        """In a native method, and between the call of a synchronized method and its lock."""
        for name, point, place in [("native", "swap AtomicReference.value", "compareAndSet"), ("lock", "Doors.enter", "Doors.visit")]:
            with self.subTest(point):
                self.replayed(name, DOORS, f"""
schedule = Schedule(world, "ann", "bob", main="Doors")
schedule.go("ann", {point!r})
schedule.finish("bob")
schedule.finish("ann")""", place, "bob ann")

    def test_a_thread_that_is_woken_is_held_until_its_turn(self):
        self.replayed("woken", BAKERY, """
schedule = Schedule(world, "ann", "bob", "baker", main="Doors")
schedule.waits("ann")
for name in ("baker", "bob", "ann"):
    schedule.finish(name)
assert schedule.woken == {0}""", "ann goes on until it waits", "loaves -1")

    def test_a_latch_within_a_line_is_refused(self):
        self.assertIn("No latches: step 1, ann goes on to shop.Counter.visit:9, in the middle of the line", self.printed)
        self.assertFalse((self.at / "Counter" / "CounterOrder.java").exists())

    @unittest.skipUnless(os.environ.get("JUNIT_CONSOLE") and shutil.which("patch"), "no JUNIT_CONSOLE or no patch")
    def test_latches_fail_until_the_bug_is_fixed(self):
        junit = os.environ["JUNIT_CONSOLE"]
        for program, name, wanted in [
                ("Till", "wrong", ["expected: <balance 15", "every step of the order came about", "1 tests failed"]),
                ("Till", "fixed", ["The order did not come about; not reached: ", "1 tests successful"]),
                ("Price", "wrong", ["expected: <price 12", "every step of the order came about", "1 tests failed"]),
                ("Transfer", "wrong", ["timed out after 10 seconds", "1 tests failed"])]:
            with self.subTest(program=program, name=name):
                exported, source = self.at / program, self.at / f"latches-{program}-{name}" / "shop"
                shutil.copytree(self.java / "shop", source)
                subprocess.run(["patch", "-p1", "-i", exported / f"{program}Order.patch"], cwd=source.parent, check=True, capture_output=True)
                if name == "fixed":
                    self.fix(source / "Till.java")
                classes = self.at / f"latches-{program}-{name}-classes"
                self.compiled(classes, [source / f"{program}.java", exported / f"{program}Order.java", exported / f"{program}OrderTest.java"], junit)
                _, said = self.tool("java", "-Dorder.seconds=2", "-jar", junit, "execute", "--disable-banner", "-cp", classes, "-c", f"shop.{program}OrderTest")
                self.assertEqual([w for w in wanted if w not in said], [], said)


if __name__ == "__main__":
    unittest.main()

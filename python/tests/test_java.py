"""determino-java: the words of the `java` command, in a world of its own. test_host_passthrough.py has it with the host."""
import contextlib
import io
import os
import pathlib
import shutil
import tempfile
import unittest

from support import CLASSES, GUESTS, is_for, said

import determino
from determino.java import Command, main

FILES = str(GUESTS / "debugged" / "files")


@contextlib.contextmanager
def in_directory(at):
    before = os.getcwd()
    os.chdir(at)
    try:
        yield
    finally:
        os.chdir(before)


class Java(unittest.TestCase):
    def runs(self, *words):
        out, wrong = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(wrong):
            status = main(["--isolated", *words])
        return status, out.getvalue().replace("\r\n", "\n"), wrong.getvalue()

    def test_a_program_prints_and_ends_as_with_java(self):
        status, out, wrong = self.runs("--seed", "7", "-Xmx64m", "-cp", CLASSES, "Wider")
        self.assertEqual((status, wrong), (0, ""))
        self.assertEqual(out, (GUESTS / "Wider.expected").read_text(encoding="utf-8"))
        status, out, _ = self.runs("-cp", FILES, "Nowhere")
        self.assertEqual(status, 1)
        self.assertIn("Error: Could not find or load main class Nowhere\nCaused by: java.lang.ClassNotFoundException: Nowhere", out)

    def test_threads_that_wait_for_each_other_are_told_and_the_run_can_be_gone_back_over(self):
        with tempfile.TemporaryDirectory() as at:
            file = os.path.join(at, "run")
            status, out, wrong = self.runs("--save", file, "-cp", FILES, "Embrace", "--memory", "-x")
            self.assertEqual((status, out), (3, "begins with --memory -x\n"))
            self.assertIn('"one"\n    at Embrace.takes:13', wrong)
            self.assertIn('"two"\n    at Embrace.takes:13', wrong)
            world = determino.World.load(file)
            self.assertEqual(world.reverse_continue("Embrace.takes:9").calls[0].line, 9)

    def test_a_program_is_told_how_it_was_started_and_where_libraries_are(self):
        def says(*words, main="Launched", **options):
            w = determino.World()
            machine = w.java(options.pop("files", CLASSES), main, arguments=words, **options)
            w.run()
            command, launcher, boot, path, wrong = said(machine).splitlines()
            self.assertEqual(launcher, "sun.java.launcher=SUN_STANDARD")
            own = "Can't load missing" if options.get("jdk") else "no missing in java.library.path: " + path.split("=")[1]
            self.assertEqual(wrong, own)
            return command.split("=")[1], boot.split("=")[1], path.split("=")[1]

        if not is_for("Linux"):
            self.skipTest("the paths are Linux's")
        usual = "/usr/java/packages/lib:/usr/lib64:/lib64:/lib:/usr/lib"
        self.assertEqual(says("a", "b c"), ("Launched a b c", "/jdk/lib", usual))
        self.assertEqual(says(environment={"LD_LIBRARY_PATH": "/opt/x:/y"})[2], "/opt/x:/y:" + usual)
        self.assertEqual(says(options=["-Djava.library.path=/a"])[2], "/a")
        self.assertEqual(says(bits=32)[2], "/usr/java/packages/lib:/lib:/usr/lib")
        own = "/jdk/lib/default:/jdk/lib"
        for jdk in [None, *filter(None, [os.environ.get("SEMERU21")])]:
            with self.subTest(jdk=jdk):
                self.assertEqual(says(jvm="openj9", jdk=jdk), ("Launched", own, own + ":/usr/lib64:/usr/lib"))
                path = says(jvm="openj9", jdk=jdk, environment={"LD_LIBRARY_PATH": "/opt/x"})[2]
                self.assertEqual(path, own + ":/opt/x:/usr/lib64:/usr/lib")

    def test_a_source_file_is_compiled_and_run(self):
        with tempfile.TemporaryDirectory() as at, in_directory(at):
            pathlib.Path("Hi.java").write_text("""public class Hi {
    public static void main(String[] args) {
        System.out.println("hi " + String.join(",", args));
        throw new IllegalStateException("on purpose");
    }
}
""")
            # What javac needs for older versions isn't in every copy of a JDK.
            has_older = (pathlib.Path(os.environ.get("JAVA_HOME", "/usr")) / "lib" / "ct.sym").exists()
            older = [("-ea", "-cp", ".", "--source", "17", "Hi.java", "a", "b")] if has_older else []
            for words in ("Hi.java", "a", "b"), *older:
                status, out, _ = self.runs(*words)
                self.assertEqual((status, out.splitlines()[0]), (1, "hi a,b"))
                self.assertIn("at Hi.main(Hi.java:4)", out)
            pathlib.Path("Wrong.java").write_text("class Wrong { int x = true; }")
            status, out, _ = self.runs("Wrong.java")
            self.assertEqual(status, 1)
            self.assertIn("Wrong.java:1: error: incompatible types: boolean cannot be converted to int", out)

    def test_words_that_ask_the_jvm_itself(self):
        def says(*words):
            c = Command(list(words))
            return c.only_tells, c.options, c.main, c.arguments

        self.assertEqual(says("-version", "Nope", "x"), (True, ["-version"], "", ["Nope", "x"]))
        self.assertEqual(says("-d", "java.sql"), (True, ["--describe-module=java.sql"], "", []))
        self.assertEqual(says("-showversion", "Main", "-version"), (False, ["-showversion"], "Main", ["-version"]))
        self.assertEqual(says("Absent.java"), (False, [], "Absent.java", []))

        def tells(*options, main=""):
            w = determino.World()
            machine = w.java(CLASSES, main, options=options)
            w.run()
            self.assertEqual(machine.status, 0)
            return said(machine)

        self.assertRegex(tells("-version"), r'^openjdk version "[0-9.]+".*\n.*\n.*mixed mode, sharing\)\n$')
        self.assertIn("\njava.sql@", tells("--list-modules"))
        self.assertIn("\nrequires java.logging transitive\n", tells("--describe-module=java.sql"))
        self.assertIn("--describe-module <module name>", tells("-help"))
        self.assertIn("-Xint", tells("-X"))
        self.assertEqual(tells("--dry-run", main="Wider"), "")
        self.assertRegex(tells("--show-version", main="Wider"), r"^openjdk [0-9]")

    def test_a_run_by_a_policy(self):
        self.assertEqual(self.runs("--policy", "quantum=50 priority=main:9 priority=c:1 priority=a:-1", "-cp", CLASSES, "Turns")[1], "cccbbbaaa")
        self.assertIn("no policy is called speed", self.runs("--policy", "speed=3", "-cp", CLASSES, "Turns")[2])

    def test_a_run_under_chaos(self):
        status, out, wrong = self.runs("--chaos", "3", "-cp", CLASSES, "Sound")
        self.assertEqual((status, out, wrong), (0, self.runs("-cp", CLASSES, "Sound")[1], ""))
        self.assertEqual(len({self.runs("--chaos", str(seed), "-cp", CLASSES, "Hasty")[1] for seed in (5, 5)}), 1)

    def test_a_run_that_is_saved_isnt_put_where_the_next_would_read_it(self):
        with tempfile.TemporaryDirectory() as at:
            status, _, wrong = self.runs("--save", os.path.join(at, "run"), "-cp", at, "Embrace")
            self.assertEqual(status, 2)
            self.assertIn("on the class path", wrong)

    def test_the_words_of_java(self):
        with tempfile.TemporaryDirectory() as at:
            for name in ("b.jar", "a.JAR", "c.txt"):
                shutil.copy(__file__, os.path.join(at, name))
            c = Command(["-Da=b", "--add-opens", "x/y=ALL-UNNAMED", "-cp", os.path.join(at, "*") + os.pathsep + "nowhere", "Main", "-cp", "z"])
            self.assertEqual((c.options, c.main, c.arguments), (["-Da=b", "--add-opens=x/y=ALL-UNNAMED"], "Main", ["-cp", "z"]))
            self.assertEqual([os.path.basename(p) for p in c.files.split(os.pathsep)], ["a.JAR", "b.jar"])
        self.assertIn("path not found: nowhere", self.runs("-cp", "nowhere", "Main")[2])
        c = Command(["-jar", "x.jar", "1"])
        self.assertEqual((c.files, c.arguments), ("x.jar", ["1"]))
        for wrong in ([], ["-cp"], ["-cp", "x"], ["@nowhere", "Main"]):
            with self.assertRaises((ValueError, OSError)):
                Command(wrong)
        for wrong in (["-m", "a/b"], ["-p", "x", "Main"]):
            self.assertEqual(self.runs(*wrong)[0], 2)

    def test_words_can_stand_in_a_file(self):
        with tempfile.TemporaryDirectory() as at:
            file = pathlib.Path(at, "words")
            file.write_text("# a remark\n-Da='b c' -Dd=\"e \\\\ f\"\n-cp \"@x y\"\n", encoding="utf-8")
            c = Command([f"@{file}", "Main", "@two"])
            self.assertEqual((c.options, c.path, c.main, c.arguments), (["-Da=b c", "-Dd=e \\ f"], "@x y", "Main", ["@two"]))

    def test_a_program_that_is_a_module(self):
        status, out, wrong = self.runs("-p", str(GUESTS / "modular" / "files"), "-m", "app/app.Main", "a", "b")
        self.assertEqual((status, wrong), (0, ""))
        self.assertTrue((GUESTS / "modular" / "real.txt").read_text(encoding="utf-8").startswith(out))
        status, _, wrong = self.runs("-p", FILES, "-m", "nope/x.Y")
        self.assertNotEqual(status, 0)
        self.assertIn("Module nope not found", wrong)

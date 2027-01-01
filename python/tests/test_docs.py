"""Runs each sample in the documentation, a page at a time, and compares what it prints with what the page says.

The page's Java is compiled into `classes`, its Python runs from top to bottom, and a `text` block is what the Python
before it prints."""
import contextlib
import importlib.util
import io
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

from support import ROOT, environment, is_for_windows

import determino
from determino._export import Made
from determino.debugger import Debugger

PAGES = [ROOT / "README.md", *sorted((ROOT / "docs").rglob("*.md"))]
BLOCK = re.compile(r"^```(\w+)\n(.*?)^```$", re.M | re.S)
JAVAC = os.path.join(os.environ.get("JAVA_HOME", "/usr"), "bin", "javac")


# JUnit's own program, for the page about it: a jar that CI fetches.
JUNIT = os.environ.get("JUNIT_CONSOLE")


def java(blocks, directory):
    for words, body in blocks:
        name = re.search(r"^public (?:final )?(?:class|record|interface) (\w+)", body, re.M)
        if "static void main(" in body:  # A whole program, public or not.
            name = name or re.search(r"^(?:final )?class (\w+)", body, re.M)
        if words == "java" and name:
            (directory / f"{name[1]}.java").write_text(body, encoding="utf-8")
    files = sorted(str(f) for f in directory.glob("*.java"))
    if files:
        path = os.pathsep.join(map(str, directory.glob("*.jar"))) or "."
        # `java.lang.foreign` is a preview of JDK 21's, and a class file that uses one says so.
        version = subprocess.run([JAVAC, "-version"], capture_output=True, text=True, check=True).stdout.split()[1].split(".")[0]
        foreign = [f for f in files if "import java.lang.foreign." in pathlib.Path(f).read_text(encoding="utf-8")] if version == "21" else []
        for options, some in [([], [f for f in files if f not in foreign]), (["--enable-preview", "--release", "21"], foreign)]:
            if some:
                subprocess.run([JAVAC, "-g", *options, "-cp", path, "-d", str(directory / "classes"), *some], check=True)


def without_jdk_lines(text):
    """The text without what differs between builds of a JDK: the line numbers of its own classes, and addresses, of which
    more or fewer are taken when the program begins."""
    text = re.sub(r"^WARNING: .*\n(?:\n(?!WARNING))?", "", text, flags=re.M)  # Of JDK 25.
    # The number of a step depends on the update of the JDK, such as 21.0.10.
    text = re.sub(r"^( *)\d+(?=  \S+  (?:load|store|swap|lock|try lock|unlock|start thread) )|(?<=, step )\d+", lambda m: (m[1] or "") + "STEP", text, flags=re.M)
    # What a program printed, shown with `repr`, on a JVM for Windows.
    text = text.replace("\\r\\n", "\\n")
    if text.startswith("steps "):  # A timeline: how long the JDK's own code takes differs a little. What each thread did in turn stays.
        states = lambda line: line[1].split()[0] + " " + re.sub(r"^#(?=W)", "", re.sub(r"(.)\1+", r"\1", re.sub(r"[+.]", "", line[2])))
        text = re.sub(r"\d+(?= to|,| for)", "STEPS", re.sub(r"^(\w+ +)([#+.BWT]+)$", states, text, flags=re.M))
    return re.sub(r"\b[4-9]\d{5}\b", "ADDRESS", re.sub(r"\b((?:java|jdk|sun)\.[\w.$<>]+(?:\(\w+\.java)?):\d+", r"\1", text)).strip()


class Samples(unittest.TestCase):
    def run_page(self, page):
        text_of_page = page.read_text(encoding="utf-8")
        blocks = BLOCK.findall(text_of_page)
        if not any(words in ("python", "commands") for words, _ in blocks):
            return
        # Samples of what only some systems do; and the emulated machine has the system of JAVA_HOME's JDK.
        release = pathlib.Path(os.environ.get("JAVA_HOME", ""), "release")
        is_21 = not release.exists() or 'JAVA_VERSION="21' in release.read_text(encoding="utf-8")
        system = re.search('OS_NAME="(.*)"', release.read_text(encoding="utf-8")) if release.exists() else None
        without = {"files.md": ("Darwin", "Windows"), "started-programs.md": ("Windows",), "failures.md": ("Darwin", "Windows"), "power-cuts.md": ("Windows",), "java-command.md": ("Darwin" if sys.platform == "linux" else "Linux", "Windows")}.get(page.name, ())
        if system and system[1] in without:
            self.skipTest("not on this system")
        with tempfile.TemporaryDirectory() as at:
            if page.name == "junit.md":
                if not JUNIT:
                    self.skipTest("no JUNIT_CONSOLE")
                shutil.copy(JUNIT, pathlib.Path(at, "junit-platform-console-standalone.jar"))
            if page.name == "world-file.md":
                pathlib.Path(at, "world.json").write_text(next(body for words, body in blocks if words == "json"), encoding="utf-8")
            if page.name == "debugger.md":  # Its program is the tutorial's.
                java(BLOCK.findall((ROOT / "docs" / "tutorial.md").read_text(encoding="utf-8")), pathlib.Path(at))
            java(blocks, pathlib.Path(at))
            kept = mock.patch.dict(os.environ, {"DETERMINO_CACHE": os.path.join(at, "kept")})
            kept.start()
            self.addCleanup(kept.stop)
            before = os.getcwd()
            os.chdir(at)
            self.addCleanup(os.chdir, before)
            for i, (words, body) in enumerate(blocks):
                if words == "commands":
                    pathlib.Path("commands").write_text(body, encoding="utf-8")
                    out = subprocess.run([sys.executable, "-m", "determino", "classes", "Till", "--commands", "commands"],
                                         input="", capture_output=True, text=True, check=True,
                                         env=environment())
                    answers = re.findall(r"^> print Till.balance\n(.*)$", out.stdout, re.M)
                    self.assertEqual(["20", "100"], answers, out.stdout)
            if page.name == "debugger.md":
                text = next(body for words, body in blocks if words == "text" and body.startswith("import determino"))
                said = []
                world = determino.World()
                world.java("classes", "Till")
                d = Debugger(world, None, said.append, Made("classes", "Till"))
                for line in ("begin Ann", "until Till.pay:6", "hold Ann", "go", "print Till.balance", "test test_till.py"):
                    d.command(line)
                self.assertEqual(pathlib.Path("test_till.py").read_text(encoding="utf-8"), text)
            names = {}
            for i, (words, body) in enumerate(blocks):
                if words != "python":
                    continue
                out = io.StringIO()
                with contextlib.redirect_stdout(out):
                    exec(compile(body, f"{page.name}, sample {i}", "exec"), names)
                if i + 1 < len(blocks) and blocks[i + 1][0] == "text":
                    if f"On JDK 21, this prints:\n\n```text\n{blocks[i + 1][1]}" in text_of_page and not is_21:
                        continue
                    printed = out.getvalue().replace("\r\n", "\n")
                    self.assertEqual(without_jdk_lines(blocks[i + 1][1]), without_jdk_lines(printed), f"{page}, sample {i}")
            os.chdir(before)

    @unittest.skipIf(sys.version_info < (3, 11), "tomllib came with Python 3.11")
    def test_the_pages_of_what_works_are_what_their_list_says(self):
        subprocess.run([sys.executable, str(ROOT / "scripts" / "what_works.py"), "--check"], check=True)

    def test_the_python_reference_is_what_the_library_says(self):
        subprocess.run([sys.executable, str(ROOT / "scripts" / "python_reference.py"), "--check"], check=True)

    @unittest.skipUnless(JUNIT, "no JUNIT_CONSOLE")
    def test_the_java_guides_samples_compile(self):
        first, *others = [body for words, body in BLOCK.findall((ROOT / "docs" / "guides" / "java.md").read_text(encoding="utf-8")) if words == "java"]
        imports = "".join(re.findall(r"^import .*\n", first, re.M))
        for i, body in enumerate([first, *(imports + b for b in others)]):
            with self.subTest(i), tempfile.TemporaryDirectory() as at:
                if not re.search(r"^[\w ]*\bclass ", body, re.M):  # Lines of a test, whose `world` can be made before.
                    lines = body.removeprefix(imports)
                    body = (f"{imports}import java.util.*;\nimport nz.rd.determino.world.*;\nimport static org.junit.jupiter.api.Assertions.*;\n"
                            f"class Lines {{\n    World world;\n    void test() throws Exception {{\n{lines}    }}\n}}\n")
                pathlib.Path(at, "TillTest.java").write_text(body, encoding="utf-8")
                done = subprocess.run([JAVAC, "-cp", JUNIT, "-sourcepath", str(ROOT / "java" / "src" / "main" / "java"), "-d", at, str(pathlib.Path(at, "TillTest.java"))],
                                      capture_output=True, text=True)
                self.assertEqual(done.returncode, 0, done.stderr)

    def test_the_screens_of_the_tour_are_what_its_keys_draw(self):
        if is_for_windows():
            self.skipTest("a machine with Windows has no signal among its faults")
        spec = importlib.util.spec_from_file_location("debugger_tour", ROOT / "scripts" / "debugger_tour.py")
        tour = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(tour)
        page = tour.PAGE.read_text(encoding="utf-8")
        self.assertGreater(len(tour.SCREEN.findall(page)), 15)
        self.assertEqual(tour.stale(page), [])
        # A screen that is not as its keys draw it is found, and what another JDK numbers differently is not.
        self.assertEqual(len(tour.stale(page.replace("* i = 1", "* i = 2"))), 1)
        self.assertEqual(tour.stale(re.sub(r"@449\d+", "@77", page).replace("after 229 steps", "after 9 steps")), [])
        # Nothing on the page is of the machine that wrote it.
        for word in ("Linux", "hertz", str(ROOT)):
            self.assertNotIn(word, page)

    def test_the_notes_of_a_release_are_its_changes_with_links_that_work_anywhere(self):
        spec = importlib.util.spec_from_file_location("release_notes", ROOT / "scripts" / "release_notes.py")
        release = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(release)
        said = release.notes("v0.2.0", "# Changes\n\n## 0.3.0\n\n- C\n\n## 0.2.0, 1 May 2026\n\n- [B](docs/b.md#x), [D](https://d.org)\n\n## 0.1.0\n\n- A\n")
        self.assertTrue(said.startswith(f"- [B]({release.HOME}v0.2.0/docs/b.md#x), [D](https://d.org)\n\n## Install"), said)
        # This version has changes to tell.
        version = re.search(r'^version = "([^"]+)"', (ROOT / "Cargo.toml").read_text(encoding="utf-8"), re.M)[1]
        self.assertIn("\n- ", release.notes(f"v{version}", (ROOT / "CHANGELOG.md").read_text(encoding="utf-8")))

    def test_links_lead_somewhere(self):
        for page in PAGES + [ROOT / "CONTRIBUTING.md"]:
            for link in re.findall(r"\]\(([^)#\s]+)(?:#[^)]*)?\)", page.read_text(encoding="utf-8")):
                if not re.match(r"\w+:", link):
                    self.assertTrue((page.parent / link).exists(), f"{page.relative_to(ROOT)} links to {link}")

    def test_links_to_headings_lead_somewhere(self):
        def anchors(page):
            """As GitHub makes them, a second one of a name with a number."""
            seen, found = {}, set()
            for head in re.findall(r"^#+ (.*)$", re.sub(r"^```.*?^```", "", page.read_text(encoding="utf-8"), flags=re.M | re.S), re.M):
                a = re.sub(r"[^\w\- ]", "", re.sub(r"\]\([^)]*\)", "", head).lower()).replace(" ", "-")
                found.add(f"{a}-{seen[a]}" if a in seen else a)
                seen[a] = seen.get(a, 0) + 1
            return found

        for page in PAGES + [ROOT / "CONTRIBUTING.md"]:
            for link, heading in re.findall(r"\]\(([^)#\s:]*)#([^)\s]+)\)", page.read_text(encoding="utf-8")):
                self.assertIn(heading, anchors(page.parent / link if link else page), f"{page.relative_to(ROOT)} links to {link}")


for page in PAGES:
    name = "test_" + re.sub(r"\W", "_", str(page.relative_to(ROOT).with_suffix("")))
    setattr(Samples, name, lambda self, page=page: self.run_page(page))

if __name__ == "__main__":
    unittest.main()

"""Programs with host passthrough: they do what they do with the host's own `java`, which is asked, too."""
import http.server
import os
import pathlib
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import urllib.request

from support import ROOT, environment

import determino

HOME = pathlib.Path(os.environ.get("JAVA_HOME", "/usr"))
BIN = HOME / "bin"


def is_for_this_computer():
    """The emulated machines take JDKs for other systems, too."""
    release = HOME / "release"
    system = {"linux": "Linux", "darwin": "Darwin"}.get(sys.platform)
    return system is not None and (BIN / "javac").exists() and (not release.exists() or f'OS_NAME="{system}"' in release.read_text(encoding="utf-8"))


class Answers(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.rfile.read(int(self.headers.get("Content-Length", 0)))
        body = b"x" * (2_000_000 if self.path == "/large" else 5)
        self.send_response(200)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    do_POST = do_GET

    def log_message(self, *_):
        pass


@unittest.skipUnless(is_for_this_computer(), "needs a JDK for this computer, with Linux or macOS")
class Real(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.at = tempfile.mkdtemp()
        cls.addClassCleanup(shutil.rmtree, cls.at)
        sources = sorted(map(str, (ROOT / "tests" / "guests" / "real").glob("*.java")))
        # Without what would make `java` say more than the program.
        cls.environment = {k: v for k, v in environment(SAID="by the test").items() if k not in ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "CLASSPATH")}
        subprocess.run([BIN / "javac", "-d", os.path.join(cls.at, "classes"), *sources], check=True, env=cls.environment, stderr=subprocess.DEVNULL)

    def begins(self, *words, java=None, options=(), **more):
        java = java or [sys.executable, "-m", "determino.java"]
        return subprocess.Popen([*java, *options, "-cp", "classes", *words], cwd=self.at, env=self.environment, text=True, stdin=subprocess.PIPE,
                                stdout=subprocess.PIPE, stderr=subprocess.PIPE, **more)

    def same(self, *words, typed=""):
        real, ours = self.begins(*words, java=[BIN / "java"]), self.begins(*words)
        expected = real.communicate(typed, timeout=60)
        try:
            had = ours.communicate(typed, timeout=100)
        except subprocess.TimeoutExpired:
            ours.send_signal(signal.SIGQUIT)  # It says where its threads are.
            try:
                had = ours.communicate(timeout=10)
            except subprocess.TimeoutExpired as e:
                had = (e.stdout or b"").decode(), (e.stderr or b"").decode()
            finally:
                ours.kill()
            self.fail(f"{words} doesn't come to its end:\n" + "\n".join(had))
        self.assertEqual((ours.returncode, *had), (real.returncode, *expected))

    def test_what_a_program_sees_around_it(self):
        self.same("Surroundings", "a", "b c", typed="one\ntwo\n")

    def test_files(self):
        self.same("Disk")

    def test_a_directory_that_it_watches(self):
        self.same("Watching")

    def test_what_files_seldom_show_and_a_child_that_reads_late(self):
        real, ours = (subprocess.run([*java, "-cp", "classes", "Seldom", count], cwd=self.at, env=self.environment, text=True, timeout=100,
                                     stdout=subprocess.PIPE, stderr=subprocess.PIPE)
                      for java, count in (([BIN / "java"], "real.count"), ([sys.executable, "-m", "determino.java"], "our.count")))
        self.assertEqual((ours.stdout, ours.stderr), (real.stdout, real.stderr))
        for count in "real.count", "our.count":
            for _ in range(100):
                said = pathlib.Path(self.at, count).read_text().strip()
                if said:
                    break
                time.sleep(0.1)
            self.assertEqual(said, "200000", count)

    def test_who_sends_to_a_closed_connection_is_told(self):
        p = self.begins("Closes")
        with socket.create_connection(("127.0.0.1", int(p.stdout.readline())), timeout=60) as s, self.assertRaises(OSError):
            self.assertEqual(p.stdout.readline(), "closed\n")
            for _ in range(200):
                s.sendall(b"x")
                time.sleep(0.05)
        p.communicate("\n", timeout=60)

    def test_processes_that_it_starts(self):
        self.same("Children")

    def test_the_network_from_inside(self):
        with http.server.ThreadingHTTPServer(("127.0.0.1", 0), Answers) as s:
            threading.Thread(target=s.serve_forever, daemon=True).start()
            self.same("Peers", str(s.server_address[1]))
            s.shutdown()

    def test_many_clients_at_once(self):
        self.many_clients()

    def test_a_sound_program_ends_as_ever_under_chaos(self):
        self.many_clients("--chaos", "1")
        self.javac("--chaos", "1")

    def many_clients(self, *options):
        p = self.begins("Echoes", "20", options=options)
        port, wrong = int(p.stdout.readline()), []

        def client(n):
            data = os.urandom(100_000 + n)
            with socket.create_connection(("127.0.0.1", port), timeout=60) as c:
                says = threading.Thread(target=lambda: (c.sendall(data), c.shutdown(socket.SHUT_WR)))
                says.start()
                had = b"".join(iter(lambda: c.recv(65536), b""))
                says.join()
            if had != data:
                wrong.append((n, len(had)))

        clients = [threading.Thread(target=client, args=(n,)) for n in range(20)]
        [c.start() for c in clients]
        [c.join() for c in clients]
        self.assertEqual(wrong, [])
        self.assertEqual(p.communicate(timeout=60), (f"{sum(100_000 + n for n in range(20))}\n", ""))

    def test_a_web_server_until_it_is_told_to_end(self):
        for number in (signal.SIGTERM, signal.SIGINT):
            p = self.begins("Served")
            port = int(p.stdout.readline())
            direct = urllib.request.build_opener(urllib.request.ProxyHandler({}))
            for path, body, answer in (("a", None, "/a 0"), ("b?c=d", b"x" * 100_000, "/b?c=d 100000")):
                with direct.open(f"http://localhost:{port}/{path}", body, timeout=60) as r:
                    self.assertEqual(r.read().decode(), answer)
            p.send_signal(number)
            self.assertEqual((*p.communicate(timeout=60), p.returncode), ("ends\n", "", 128 + number))

    def test_one_that_waits_for_ever_tells_where_and_ends_by_a_signal(self):
        p = self.begins("Waits")
        self.assertEqual(p.stdout.readline(), "waits\n")
        time.sleep(1)
        p.send_signal(signal.SIGQUIT)
        said = [p.stdout.readline() for _ in range(3)]
        self.assertEqual(said, ["The threads:\n", '"main"\n', "    at java.lang.Object.wait0\n"])
        self.assertIsNone(p.poll())
        while "Waits.main:" not in p.stdout.readline():
            pass
        p.send_signal(signal.SIGTERM)
        self.assertEqual((p.communicate(timeout=60)[1], p.returncode), ("", 128 + signal.SIGTERM))

    def test_modules_beside_a_class_path(self):
        self.same("-p", str(ROOT / "tests" / "guests" / "modular" / "files"), "--add-modules", "app", "Waits", "modules")

    def test_javac_writes_the_same_classes(self):
        self.javac()

    def javac(self, *options):
        source = str(ROOT / "tests" / "guests" / "real" / "Echoes.java")
        shutil.rmtree(os.path.join(self.at, "ours"), ignore_errors=True)
        p = self.begins("-m", "jdk.compiler/com.sun.tools.javac.Main", "-d", "ours", source, options=options)
        self.assertEqual(p.communicate(timeout=200), ("", ""))
        for name in os.listdir(os.path.join(self.at, "ours")):
            self.assertEqual(pathlib.Path(self.at, "ours", name).read_bytes(), pathlib.Path(self.at, "classes", name).read_bytes())

    def test_a_run_is_saved_and_gone_back_over_with_nothing_of_it_left(self):
        with tempfile.TemporaryDirectory() as at:
            shutil.copytree(os.path.join(self.at, "classes"), os.path.join(at, "classes"))
            file = os.path.join(self.at, "served")
            command = [sys.executable, "-m", "determino.java", "--save", file, "-cp", os.path.join(at, "classes")]
            p = subprocess.Popen([*command, "Served"], text=True, stdout=subprocess.PIPE, env=self.environment)
            port = int(p.stdout.readline())
            direct = urllib.request.build_opener(urllib.request.ProxyHandler({}))
            for path in ("one", "two"):
                direct.open(f"http://localhost:{port}/{path}", timeout=60).close()
            p.send_signal(signal.SIGTERM)
            self.assertEqual((*p.communicate(timeout=60), p.returncode), ("ends\n", None, 143))
        world = determino.World.load(file)
        machine = world.machines[0]
        self.assertEqual((machine.console, machine.status), (f"{port}\nends\n", 143))
        asked = []
        while world.reverse_continue("Served.lambda$main$0"):
            asked.append(machine.console)
        self.assertEqual(asked, [f"{port}\n"] * 2)
        # On from there it goes as it went, by runs and by steps.
        first = world.threads[3]
        self.assertEqual((first.name, first.calls[0].line), ("HTTP-Dispatcher", 9))
        self.assertTrue(first.step())
        self.assertEqual((world.run("Served.lambda$main$0").reason, machine.status), ("reached", None))
        self.assertEqual((world.run().reason, machine.status), ("idle", 143))

    def test_what_comes_in_a_recording_wakes_the_same_threads(self):
        """Output of processes comes while other threads have their turn, too."""
        for main in ("Children", "Disk"):
            with self.subTest(main), tempfile.TemporaryDirectory() as at:
                file = os.path.join(self.at, main + ".world")
                command = [sys.executable, "-m", "determino.java", "--save", file, "-cp", os.path.join(self.at, "classes"), main]
                ran = subprocess.run(command, cwd=at, env=self.environment, text=True, capture_output=True, timeout=100)
                self.assertEqual((ran.returncode, ran.stderr), (0, ""))
                world = determino.World.load(file)
                # What a process writes to the terminal by itself isn't the program's.
                self.assertLessEqual(set(world.machines[0].console.splitlines()), set(ran.stdout.splitlines()))
                self.assertEqual(world.machines[0].status, 0)
                copy = world.copy()
                self.assertTrue(copy.undo())
                self.assertFalse(copy.state_equals(world))
                copy.run()
                self.assertTrue(copy.state_equals(world))

    def test_a_copy_goes_back_while_the_real_one_goes_on(self):
        code = """
import determino
world = determino.World()
machine = world.java("classes", "Echoes", arguments=["0"], os="host-passthrough")
world.history = True
world.run("Echoes.main")
world.run()
copy = world.copy()
assert copy.machines[0].status == machine.status == 0
copy.reverse_continue("Echoes.main:14")
assert copy.machines[0].console == "" and machine.console.endswith("\\n0\\n")
try:
    world.undo()
except determino.NotModelled as e:
    print(e)
"""
        out = subprocess.run([sys.executable, "-c", code], cwd=self.at, env=self.environment, text=True, capture_output=True, timeout=100)
        self.assertEqual(out.stderr, "")
        self.assertIn("only a copy of this world can step back", out.stdout)

    def test_threads_can_be_held_and_without_a_history_nothing_is_kept(self):
        world = determino.World()
        machine = world.java(os.path.join(self.at, "classes"), "Served", os="host-passthrough")
        main = world.run("Served.main").thread
        self.assertEqual(main.name, "main")
        for what in (world.copy, lambda: world.save("nowhere")):
            with self.assertRaisesRegex(ValueError, "history = True"):
                what()
        self.assertIsNone(machine.status)

    def test_there_is_one_such_machine_at_most(self):
        world = determino.World()
        world.java("nowhere", "A", os="host-passthrough")
        with self.assertRaisesRegex(ValueError, "only one"):
            world.java("nowhere", "B", os="host-passthrough")

    def test_settings_of_an_emulated_system_are_refused(self):
        world = determino.World()
        for name, value in [("disk", "ext4"), ("user", 0), ("ipv6", True), ("start", False), ("environment", {"A": "1"})]:
            with self.assertRaisesRegex(ValueError, f"`{name}` is a setting of the emulated system"):
                world.java("nowhere", "A", os="host-passthrough", **{name: value})
        with self.assertRaisesRegex(ValueError, 'os must be "emulated" or "host-passthrough"'):
            world.java("nowhere", "A", os="linux")
        self.assertEqual(world.machines, [])


if __name__ == "__main__":
    unittest.main()

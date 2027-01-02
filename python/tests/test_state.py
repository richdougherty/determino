"""A world's own state as a tree, and the components of a machine that show it as text."""
import unittest
from unittest import mock

from support import world

import determino
from determino import _state
from determino.debugger import Debugger, main


class State(unittest.TestCase):
    def test_a_path_leads_into_the_world(self):
        w, m = world("Buffers", memory="x86")
        self.assertEqual(w.state("machines/0/name", 0), "m0")
        self.assertIn(w.state("machines/0/system"), ("Linux", "Mac", "Windows"))
        self.assertEqual(set(w.state("", 1)), {"machines", "network", "passthrough_machine", "runtime"})
        self.assertEqual(w.state("machines/0/processes/0/program/Jvm/main"), "Buffers")
        self.assertIsInstance(w.state("machines/0/processes/0/program/Jvm/class_names/java/lang/Object"), int)

    def test_what_is_deep_or_long_is_counted(self):
        w, m = world("Buffers")
        self.assertEqual(w.state(depth=0), {"...": "4 entries"})
        self.assertEqual(w.state("machines", 1), [{"...": "24 entries"}])
        space = w.state("machines/0/processes/0/memory/space", 1)
        self.assertEqual(space["own"]["..."], "2 entries")
        own = w.state("machines/0/processes/0/memory/space/own", 2)
        self.assertGreater(own["bytes"], 100_000)
        self.assertRegex(own["pages"]["..."], r"^\d+ entries$")
        objects = w.state("machines/0/processes/0/program/Jvm/objects", 1)
        self.assertRegex(objects["..."], r"^\d{4,} entries$")
        self.assertEqual((len(objects["first"]), _state.count(objects) > 1000), (100, True))
        more = w.state("machines/0/processes/0/program/Jvm/objects/100..103", 2)
        self.assertEqual([set(o) for o in more.values()], [{"at", "class", "kind", "words"}] * 3)
        self.assertLess(len(repr(w.state("", 4))), 1_000_000)

    def test_a_path_that_leads_nowhere_names_what_is_there(self):
        w, m = world("Buffers")
        with self.assertRaisesRegex(ValueError, "no entry `engines` at the top; entries: machines, network, passthrough_machine, runtime"):
            w.state("engines")
        with self.assertRaisesRegex(ValueError, "no entry `3` at machines; entries: 0"):
            w.state("machines/3/name")
        with self.assertRaisesRegex(ValueError, "machines/0/name is a text, which has no entries"):
            w.state("machines/0/name/first")

    def test_a_part_of_the_state_has_the_name_that_an_operating_system_gives_it(self):
        from determino._state import usual_name
        self.assertEqual(usual_name("machines/0/processes/0/numbers"), "fd_table")
        self.assertEqual(usual_name("machines/0/open"), "open_files")
        # A name that is not sure is not given.
        self.assertIsNone(usual_name("machines/0/processes/0/jvm"))
        self.assertIsNone(usual_name("machines"))

    def test_the_state_follows_the_program(self):
        w, m = world("Buffers", memory="x86")
        m.begin("Thread-0").until("load Buffers.y")
        buffers = w.state("machines/0/processes/0/memory/backend/StoreBuffers", 3)
        # By the thread's number.
        self.assertEqual({t: len(b) for t, b in buffers.items()}, {"0": 0, "1": 1})
        self.assertEqual(buffers["1"][0]["value"], 1)
        self.assertIn("queued in thread 1's store buffer: Buffers.x = 1", m.look("stores"))

    def test_each_component_is_text(self):
        w, m = world("Buffers", memory="x86")
        self.assertEqual(determino.COMPONENTS, ["machines", "os", "processors", "clock", "threads", "memory", "stores", "locks", "jvm",
                                                "heap", "native", "compiler", "gone", "disk", "writes", "console", "net", "links"])
        for component in determino.COMPONENTS:
            self.assertIsInstance(m.look(component), str)
        self.assertRegex(m.look("machines"), r"machine 0 m0: \w+, 10\.0\.0\.1, 1 of 1 processes running, 1 threads")
        self.assertIn("process 0/0: pid 1, java Buffers (HotSpot, JDK ", m.look("os"))
        self.assertIn("process 0/0: amd64, memory model x86, 4 available processors reported to JVM", m.look("processors"))
        self.assertRegex(m.look("heap"), r"\n +\d+ +\d+  java.lang.String\n")
        self.assertIn("0 methods compiled", m.look("compiler"))

    def test_the_compiler_component_has_the_compiled_code(self):
        w, m = world("Compiles")
        m.outputs("")
        w.run(m.outputs("loads"))
        name = "Compiles.loads(LCompiles$Box;I)I"
        m.compile(name)
        shown = m.look("compiler")
        self.assertIn("process 0/0: 1 methods compiled, ", shown)
        self.assertRegex(shown, rf"{name.replace('(', '.(').replace('$', '.').replace(')', '.)')}: compiled by C2 with \d+, as method \d+\n")
        self.assertRegex(shown, r"\n      0 \S")


class Descriptions(unittest.TestCase):
    def test_the_descriptions_are_of_fields_that_the_state_has(self):
        w, _ = world("Buffers", disk="ext4")
        parts = ["", "machines/0", "machines/0/disk", "machines/0/disk/ext4", "machines/0/sockets", "machines/0/processes/0",
                 "machines/0/processes/0/program/Jvm", "network"]
        for path in parts:
            with self.subTest(path=path):
                keys = frozenset(w.state(path, 1))
                about = _state.descriptions(keys)
                self.assertGreater(len(about), len(keys) / 2, sorted(keys - set(about)))
        self.assertEqual(_state.descriptions(frozenset(("no", "such", "struct"))), {})


class Limits(unittest.TestCase):
    def test_a_long_list_comes_whole_if_it_is_asked_for(self):
        w, _ = world("Buffers")
        w.run()
        cut = w.state("machines/0/processes/0/program/Jvm/objects", 1)
        count = int(cut["..."].split()[0])
        self.assertEqual(len(cut["first"]), 100)
        self.assertEqual(len(w.state("machines/0/processes/0/program/Jvm/objects", 1, limit=None)), count)
        self.assertEqual(len(w.state("machines/0/processes/0/program/Jvm/objects", 1, limit=7)["first"]), 7)


class Commands(unittest.TestCase):
    def setUp(self):
        self.world, self.machine = world("Buffers")
        self.said = []
        self.debugger = Debugger(self.world, None, self.said.append)

    def say(self, line):
        del self.said[:]
        self.debugger.command(line)
        return "\n".join(self.said)

    def test_state_shows_a_place_as_lines(self):
        self.assertEqual(self.say("state machines/0/name"), '"m0"')
        self.assertEqual(self.say("state").splitlines(), ["machines: 1 entry", "network: 7 entries", "passthrough_machine: null", 'runtime: [0, null, "", "", ""]'])
        counter = self.say("state machines/0/counter").splitlines()
        self.assertRegex("\n".join(counter[:2]), r"^cycles: (\d+)\nhertz: \1$")
        self.assertIn("  counter: 4 entries", self.say("state machines 2").splitlines())
        self.assertIn("no entry `nothing` at the top", self.say("state nothing"))
        self.assertRegex(self.say("state machines/0/processes/0/program/Jvm/objects"), r"^\d+ entries, of which the first:\n  0: 4 entries\n  1: 4 entries\n")

    def test_look_shows_the_new_components(self):
        self.assertIn("-- heap: ", self.say("look"))
        self.assertIn("fd 1: open file 0, Console", self.say("look os"))
        self.assertEqual(self.say("look os fd")[-28:], "  fd 2: open file 0, Console")

    def test_the_program_is_named_as_for_java(self):
        with mock.patch.object(determino.World, "java", side_effect=ValueError("enough")) as java, mock.patch("sys.stderr"):
            self.assertEqual(main(["--memory", "x86", "-cp", "a:b", "Main", "-v", "--seed", "3"]), 2)
        self.assertEqual(java.call_args.args, ("a:b", "Main"))
        self.assertEqual((java.call_args.kwargs["arguments"], java.call_args.kwargs["memory"]), (["-v", "--seed", "3"], "x86"))
        self.assertNotIn("seed", java.call_args.kwargs)
        with mock.patch.object(determino.World, "java", side_effect=ValueError("enough")) as java, mock.patch("sys.stderr"):
            main(["-classpath=classes", "--seed=3", "Main"])
        self.assertEqual((java.call_args.args, java.call_args.kwargs["seed"]), (("classes", "Main"), 3))
        with mock.patch.object(determino.World, "load", side_effect=ValueError("enough")) as load, mock.patch("sys.stderr"):
            main(["--load", "saved"])
            main(["saved", "--load"])
        self.assertEqual(load.call_args_list, [mock.call("saved"), mock.call("saved")])


if __name__ == "__main__":
    unittest.main()

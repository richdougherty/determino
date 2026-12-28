"""Loads and stores by the processor's rules, and the garbage collector."""
import re
import unittest

from support import GUESTS, said, world

import determino
from determino.debugger import Debugger


class Memory(unittest.TestCase):
    def test_a_script_makes_both_threads_read_zero(self):
        w, jvm = world("Buffers", memory="x86")
        a, b = jvm.begin("Thread-0"), None
        a.until("load Buffers.y").step()
        self.assertEqual(a.calls[0].method, "lambda$main$0")
        b = jvm.begin("Thread-1", hold=[a])
        b.until("load Buffers.x").step()
        self.assertEqual((jvm.static_field("Buffers.x"), jvm.static_field("Buffers.y")), (0, 0))
        w.run()
        self.assertEqual(said(jvm), "0,0\n")

    def test_a_long_comes_in_two_halves_on_32_bits(self):
        # The one thread has stored the high half when the other loads both.
        for memory in "x86", "armv7":
            try:
                w, jvm = world("TwoWords", arguments=["static"], memory=memory, bits=32)
            except ValueError as e:
                # JAVA_HOME's JDK is this computer's, and that may be one for macOS or Windows.
                self.assertIn("needs a JDK for Linux", str(e))
                continue
            a = jvm.begin("Thread-0").until("store TwoWords.all")
            if memory == "x86":
                a.high_first()
                jvm.settle()
            else:
                # The low half can be put off there, and that is how the high one comes first.
                a.put_off().step()
            jvm.begin("Thread-1", hold=[a]).alone()
            w.run()
            self.assertEqual(said(jvm), "ffffffff00000000\n", memory)
        with self.assertRaises(ValueError):
            world("TwoWords", bits=16)

    def test_a_script_says_what_a_collection_takes_and_in_which_order(self):
        w, jvm = world("Goes", gc=True)
        jvm.main.until(determino.text("Goes.asked = 1"))
        found = {g.object.name: g for g in jvm.would_clear() if determino.class_name(g.object) == "Goes$Node"}
        self.assertEqual(list(found), ["above", "below", "other"])
        [mine] = [i for i in jvm.main.idle_locals if getattr(i.object, "name", None) == "mine"]
        jvm.main.forget(mine)
        jvm.collect(keep=[found["above"]], first=[found["other"]])
        w.run()
        self.assertEqual(said(jvm), "above there; below there; other gone; mine gone;  mine other\n")

    def test_a_script_finds_what_keeps_a_class_loader(self):
        w, jvm = world("Plugins", gc=True)
        jvm.main.until("java.lang.System.gc")
        loader = jvm.static_field("Plugins.last").referent
        path = [re.sub("@[0-9]+", "", line) for line in jvm.gc_root_path(loader)]
        self.assertEqual(path, ["Plugins.atExit", "java.util.ArrayList.elementData", "java.lang.Object[][0]",
                                "Plugins$Clock of loader 1: its class", "Plugins$PluginLoader"])
        lines = []
        Debugger(w, None, lines.append).command("gcroot Plugins.last.referent")
        self.assertIn("  Plugins.atExit", lines)
        # The first element of the list is let go.
        jvm.change(jvm.static_field("Plugins.atExit").elementData, 0, None)
        self.assertEqual(jvm.gc_root_path(loader), [])
        w.run()
        self.assertEqual(said(jvm).strip(), "unloaded")

    def test_a_script_sees_which_thread_holds_an_object(self):
        w, jvm = world("Plugins", gc=True)
        jvm.main.until("Plugins$PluginLoader.loadClass")
        path = jvm.gc_root_path(jvm.object_at(jvm.main.calls[0].locals[0]))
        self.assertEqual(path[0], "thread 0: local 0 of Plugins.load")

    def test_two_threads_remove_from_a_queue_of_openj9s(self):
        # Both are woken for the one reference. The second goes on without, but for HotSpot.
        folder = str(GUESTS / "openj9" / "classes")
        for options, nothing in ({"jvm": "openj9"}, 1), ({"jvm": "openj9", "quirks": {"openj9-remove-null": False}}, 0), ({}, 0):
            w = determino.World()
            try:
                jvm = w.java(folder, "Removes", **options)
            except ValueError as e:
                self.assertIn("is here only for Linux on 64 bits", str(e))
                continue
            w.run()
            self.assertEqual(said(jvm), f"a reference: 1, nothing: {nothing}\n", options)
        with self.assertRaises(ValueError):
            world("Given", jvm="jikes")

    def test_views_from_a_script(self):
        w, jvm = world("Buffers", memory="arm")
        a = jvm.begin("Thread-0")
        b = jvm.begin("Thread-1", hold=[a])
        a.until("store Buffers.x").step()
        x = jvm.views("Buffers.x")
        self.assertEqual((x.in_memory, x[a].may_load, x["Thread-1"].may_load, x[b].on_its_way), (1, [1], [1, 0], []))
        arguments = jvm.main.calls[-1].local(0)
        self.assertRaises(ValueError, jvm.views, arguments, 0)


if __name__ == "__main__":
    unittest.main()

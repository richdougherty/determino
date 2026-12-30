"""Calls, objects, and the names of classes."""
import os
import unittest

from support import CLASSES, world

import determino


class Values(unittest.TestCase):
    def test_calls_lead_to_objects(self):
        w, jvm = world("Buffers")
        at = w.run(until="Buffers.main:16")
        self.assertEqual((at.thread, at.point), (jvm.main, determino.line("Buffers.main", 16)))
        call = jvm.main.calls[0]
        self.assertEqual((call.class_name, call.method, call.line), ("Buffers", "main", 16))
        self.assertEqual(list(call.local(0)), [])
        thread = call.local(1)
        self.assertEqual((determino.class_name(thread), thread.name), ("java.lang.Thread", "Thread-0"))
        self.assertEqual(determino.fields(thread)["name"], "Thread-0")
        self.assertEqual(jvm.object_at(determino.address(thread)), thread)
        with self.assertRaises(AttributeError):
            thread.nothing

    def test_a_class_path_of_this_computer_gives_calls_and_fields_the_same_names(self):
        w = determino.World()
        jvm = w.java(os.pathsep.join(["no-such.jar", CLASSES]), "OneName")
        w.run()
        worker = jvm.threads[-1]
        self.assertEqual(jvm.static_field("OneName.started"), 1)
        self.assertTrue(worker.inside("LockSupport.park") and worker.inside("Thread.run"))
        self.assertFalse(worker.inside("OneName.main"))
        begun = determino.World()
        main = begun.java(os.pathsep.join(["no-such.jar", CLASSES]), "OneName").main
        main.until("OneName.main")
        self.assertEqual((main.calls[0].class_name, main.calls[0].loader is None), ("OneName", False))


if __name__ == "__main__":
    unittest.main()

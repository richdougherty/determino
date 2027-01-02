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
        self.assertTrue(worker.on_stack("LockSupport.park") and worker.on_stack("Thread.run"))
        self.assertFalse(worker.on_stack("OneName.main"))
        begun = determino.World()
        main = begun.java(os.pathsep.join(["no-such.jar", CLASSES]), "OneName").main
        main.until("OneName.main")
        self.assertEqual((main.calls[0].class_name, main.calls[0].loader is None), ("OneName", False))

    def test_of_an_array_only_what_is_asked_for_is_read(self):
        w = determino.World()
        jvm = w.java(CLASSES, "Vast", options=["-Xmx31g"])
        w.run()
        numbers, objects = jvm.static_field("Vast.numbers"), jvm.static_field("Vast.objects")
        self.assertEqual((determino.class_name(numbers), len(numbers), len(objects)), ("long[]", 2_000_000_000, 2_000_000_000))
        self.assertEqual((numbers[0], numbers[-1], numbers[-2:], numbers[:-3:-1]), (0, 42, [0, 42], [42, 0]))
        self.assertEqual(next(iter(numbers)), 0)
        for i in (2_000_000_000, -2_000_000_001):
            with self.assertRaises(IndexError):
                numbers[i]
        last = jvm.static_field("Vast.LAST")
        self.assertEqual(objects[-1], last)
        self.assertEqual(jvm.references_to(last), ["Vast.LAST", f"java.lang.Object[]@{determino.address(objects)}[1999999999]"])

    def test_an_expression_is_evaluated_and_the_world_stays_as_it_is(self):
        w, jvm = world("Evaluates")
        w.run(until="Evaluates.here")
        main, before = jvm.main, w.copy()
        self.assertEqual(main.evaluate("list.size() * n + 0.5", call=1), 10.5)
        self.assertEqual(main.evaluate("this.who() + more + list", {"more": 3}, call=1), "plain3[a, bc]")
        self.assertEqual(main.evaluate("x / 2 + y.size()", {"x": determino.Slot(1, "I"), "y": determino.Slot(2, "Ljava/util/List;")}, call=1), 4)
        with self.assertRaisesRegex(ValueError, "x: slot 1 holds no Ljava/util/List;"):
            main.evaluate("x", {"x": determino.Slot(1, "Ljava/util/List;")}, call=1)
        # An object that is there is this world's; what a method changed is the copy's.
        self.assertEqual(main.evaluate("numbers", call=1)._process._world, w)
        self.assertEqual(determino.fields(main.evaluate("next", call=1))["own"], 11)
        self.assertEqual(main.evaluate("adds(2)", call=1), 9)
        self.assertEqual(determino.class_name(main.evaluate("new StringBuilder(name)", call=1)), "java.lang.StringBuilder")
        self.assertTrue(w.state_equals(before))
        # A private member of another class, a lambda, and an array.
        self.assertEqual(main.evaluate("map.entrySet().stream().map(e -> e.getKey() + name.hash).toList().toString()", call=1)[:4], "[one")
        self.assertEqual(main.evaluate("new int[] {n, 2}[0]", call=1), 5)
        for wrong, why in [
            ("nobody + 1", "nobody cannot be resolved to a variable"),
            ("fails(3)", "java.lang.IllegalStateException: no 3"),
            ("list.", "Syntax error"),
        ]:
            with self.assertRaisesRegex(ValueError, why):
                main.evaluate(wrong, call=1)


if __name__ == "__main__":
    unittest.main()

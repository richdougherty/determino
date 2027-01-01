"""HotSpot's compiled code and intrinsics, and the quirks that they have."""
import unittest

from support import CLASSES, is_for_linux, world

import determino


class Compiler(unittest.TestCase):
    def test_a_method_is_compiled_in_the_ways_that_were_asked_for(self):
        w, jvm = world("Moves$Waits")
        a = jvm.begin("Thread-0").until("Moves$Waits.a")
        with self.assertRaises(ValueError):
            jvm.compile("Moves$Waits.nothing")
        with self.assertRaises(ValueError):
            jvm.compile("Moves$Waits.a", loops=1)
        asked = []
        compiled = jvm.compile("Moves$Waits.a", loop=lambda what: asked.append(what) or 1)
        self.assertEqual([(about, taken) for about, taken, _, _ in compiled.choices if about == "loop"], [("loop", 1)])
        self.assertEqual(asked, [what for about, _, _, what in compiled.choices if about == "loop"])
        self.assertIn(compiled.number, jvm.code_variants("Moves$Waits.a", "loop"))
        self.assertIn(f"compiled from 0 with {compiled.number}", jvm.code("Moves$Waits.a"))
        self.assertIn("loop 1 of", repr(compiled))
        # The thread was in the method already, so it is in the interpreter still.
        self.assertIn("loop", [choice[0] for choice in a.compile_loop().choices])
        jvm.discard_code("Moves$Waits.a")
        w.run()
        self.assertEqual(jvm.status, 0)

    def test_methods_that_call_each_other_are_inlined_in_themselves_only_if_asked(self):
        """Four such methods made too many choices for one number, when each copy of a call had a choice of its own."""
        for jvm_name in ["hotspot", "openj9"] if is_for_linux() else ["hotspot"]:
            with self.subTest(jvm=jvm_name):
                w = determino.World()
                jvm = w.java(CLASSES + "/../openj9/classes", "Again", jvm=jvm_name)
                while "\n" not in jvm.console:
                    w.run(max_steps=2000)
                nested = jvm.compile("Again.a", nested=1)
                self.assertEqual({c[1] for c in nested.choices if c[0] == "recursion"}, {0})
                for method, calls in [("Again.fact", 1), ("Again.fib", 4 if jvm_name == "hotspot" else 8)]:
                    jvm.compile(method, recursion=1)
                    code = jvm.code(method)
                    lines = code[code.index("compiled from"):].splitlines()
                    # Not where it tells of the choices.
                    self.assertEqual(sum("call Again." in l and " of 2: " not in l for l in lines), calls)
                w.run()
                first, second, _ = jvm.console.splitlines()
                self.assertEqual(first, second)

    def test_a_script_names_the_class_whose_method_is_inlined(self):
        for jvm_name in ["hotspot", "openj9"] if is_for_linux() else ["hotspot"]:
            with self.subTest(jvm=jvm_name):
                w, jvm = world("BufferAccess$Direct", jvm=jvm_name)
                jvm.begin("Thread-0").until("BufferAccess$Direct.a")
                method = "BufferAccess$Direct.a"
                self.assertIn(("receiver", 0), [(c[0], c[1]) for c in jvm.compile(method).choices])
                jvm.compile(method, receiver="java.nio.DirectByteBuffer", nested=1)
                self.assertIn("PutAt(Int, Plain)", jvm.code(method))
                with self.assertRaisesRegex(ValueError, "no call here can have the method of java.lang.String inlined"):
                    jvm.compile(method, receiver="java.lang.String")
                with self.assertRaisesRegex(ValueError, "only receiver takes the name of a class"):
                    jvm.compile(method, nested="DirectByteBuffer")
                w.run()
                self.assertEqual(jvm.status, 0)

    def test_the_elements_of_a_vector_instruction_go_in_the_order_that_was_asked_for(self):
        w, jvm = world("Copying")
        jvm.intrinsic("java.lang.System.arraycopy", steps="vector")
        copier = jvm.begin("copier").until("store int[]")
        copier.access_element_first(7).access_element_first(0).access_element_first(3)
        self.assertEqual(list(jvm.static_field("Copying.TO")), [1, 0, 0, 1, 0, 0, 0, 1, 0, 0])
        with self.assertRaises(determino.NotReached):
            copier.access_element_first(7)

    def test_the_quick_compiler_can_give_a_thread_its_own_old_value(self):
        w, jvm = world("Quick")
        jvm.main.until("new Thread")
        jvm.compile_c1("Quick.one")
        self.assertIn("compiled from 0 quickly", jvm.code("Quick.one"))
        jvm.main.until("store Quick.w")
        jvm.thread("Thread-0").run_alone()
        w.run()
        # Java would have it find 12.
        self.assertEqual(jvm.console.splitlines()[4], "11")

    def test_what_was_compiled_too_early_is_told(self):
        w, jvm = world("Quick")
        jvm.main.until("new Thread")
        places = jvm.compile("Quick.two").uncompiled
        self.assertEqual({(p.method, p.reason) for p in places}, {("Quick.two", "unresolved")})
        self.assertEqual(places[0].instruction.line, 20)
        # C1 finds the fields by itself, as their class is there.
        self.assertEqual(jvm.compile_c1("Quick.two").uncompiled, [])
        self.assertIn("not compiled, unresolved: Quick.two:20", repr(jvm.compile("Quick.two")))
        w.run()
        self.assertEqual(jvm.compile("Quick.two").uncompiled, [])

    def test_a_quirk_is_as_in_the_release_or_switched(self):
        self.assertTrue(world("Quick")[1].quirks["c1-keeps-own-stores"])
        w, jvm = world("Quick", quirks={"c1-keeps-own-stores": False})
        self.assertFalse(jvm.quirks["c1-keeps-own-stores"])
        jvm.main.until("new Thread")
        jvm.compile_c1("Quick.one")
        jvm.main.until("store Quick.w")
        jvm.thread("Thread-0").run_alone()
        w.run()
        self.assertEqual(jvm.console.splitlines()[4], "12")
        with self.assertRaisesRegex(ValueError, "there is no quirk c2"):
            world("Quick", quirks={"c2": True})

    def test_hotspots_own_code_for_a_method_is_switched_off_at_the_start_or_later(self):
        steps = []
        method = "sun.security.provider.SHA2.implCompress0"
        for options, later in (((), None), (["-XX:-UseSHA256Intrinsics"], None), ((), "UseSHA256Intrinsics"), ((), method), ((), "all")):
            w = determino.World()
            jvm = w.java(CLASSES, "Hashed", options=options)
            if later:
                # No JVM has code of its own for these: they are for `steps="whole"`.
                self.assertEqual({name for name, way in jvm.intrinsics.items() if way != "element"}, {"bignum"})
                jvm.intrinsic(later, on=False)
            self.assertEqual(jvm.intrinsics["UseSHA256Intrinsics"], "off" if options or later else "element")
            self.assertEqual(jvm.intrinsics["UseSHA512Intrinsics"], "off" if later == "all" else "element")
            steps.append(w.run().steps)
            self.assertIn("saw ", jvm.console)
        self.assertEqual(steps[1:4], [steps[1]] * 3)
        self.assertGreater(steps[1], steps[0] + 10_000)
        # Other methods are in Java then, too.
        self.assertGreater(steps[4], steps[1])
        with self.assertRaises(ValueError):
            jvm.intrinsic("UseSHA", on=False)

    def test_the_steps_of_a_sum_are_chosen(self):
        taken = []
        for steps in ("element", "word", "whole"):
            w = determino.World()
            jvm = w.java(CLASSES, "Sums", arguments=["CRC32", "0", "8"])
            jvm.intrinsic("java.util.zip.CRC32.updateBytes0", steps=steps)
            self.assertEqual(jvm.intrinsics["UseCRC32Intrinsics"], steps)
            taken.append(w.run().steps)
            self.assertIn("saw ", jvm.console)
        self.assertEqual(sorted(taken, reverse=True), taken)
        with self.assertRaisesRegex(ValueError, "can't be whole"):
            jvm.intrinsic("_equalsU", steps="whole")

    def test_a_quick_part_of_a_run_leaves_everything_as_it_was(self):
        for memory in ("x86", "power"):
            w = determino.World()
            jvm = w.java(CLASSES, "PutOff", memory=memory)
            jvm.intrinsic("UseSHA256Intrinsics", on=False)
            before = jvm.intrinsics
            with jvm.fast_forward():
                self.assertEqual(jvm.intrinsics["UseCRC32Intrinsics"], "whole")
                self.assertEqual(jvm.intrinsics["UseSHA256Intrinsics"], "off")
                with jvm.fast_forward():
                    a = jvm.begin("Thread-0").until("store PutOff.plain")
                a.step()
                self.assertFalse([s for s in w.possible_steps() if s.startswith(("drain", "reach"))])
            self.assertEqual(jvm.intrinsics, before)
            # Now it is the processor's again: a store waits, or can be put off.
            a.until("store PutOff.after")
            if memory == "power":
                self.assertIn("later 0/0/1", w.possible_steps())
            else:
                a.step()
                self.assertIn("drain 0/0/1", w.possible_steps())
            w.run()
            self.assertEqual(jvm.console.split(), ["4"])


if __name__ == "__main__":
    unittest.main()

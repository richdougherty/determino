"""C functions that a program calls with a Linker: the C library's, and the script's."""
import os
import struct
import unittest

from support import ROOT, said, world

from determino import NativeLibrary, NativeMemoryError, NotModelled, World

C_LIBRARY = """3 true
7
1 0 0 1
0 0
77 77 78
5 Q
"""


def library(jvm, name="*shapes*"):
    seen = []

    def mixes(call, *arguments):
        seen.append((arguments[:5], call.read_c_string(arguments[5]).decode(), call.method, call.library))
        return 2.25

    def moves(call, point, by):
        kind, x, y = struct.unpack("<bxxxiq", point)
        return struct.pack("<bxxxiq", kind, x + by, y + by)

    def fails(call):
        call.set_errno(11)
        return -1

    NativeLibrary(jvm, name, functions={"mixes": mixes, "moves": moves, "fails": fails, "absent": None})
    return seen


def jvms():
    yield {}
    if os.environ.get("SEMERU21"):
        yield {"jvm": "openj9", "jdk": os.environ["SEMERU21"]}


class ForeignFunctions(unittest.TestCase):
    def test_a_program_calls_the_c_library(self):
        for options in jvms():
            with self.subTest(options):
                w, jvm = world("Foreign", options=["--enable-preview"], **options)
                w.run()
                self.assertTrue(said(jvm).endswith(C_LIBRARY), jvm.console)

    def test_a_program_calls_c_functions_of_the_script(self):
        for options in jvms():
            with self.subTest(options):
                w, jvm = world("Foreign", options=["--enable-preview"], arguments=["/tmp/libshapes.so.2"], **options)
                seen = library(jvm)
                w.run()
                self.assertTrue(said(jvm).endswith(C_LIBRARY + "false\n2.25\n1 12 13\n-1 11\n"), jvm.console)
                self.assertEqual(seen, [((-2, "é", -3, 1.5, True), "héllo", "mixes", "*shapes*")])

    def test_a_c_function_reads_and_writes_an_array_of_java_s(self):
        # Of JDK 22 and later: `Linker.Option.critical(true)`.
        def total(call, numbers, count, more):
            found = struct.unpack(f"<{count}i", call.read(numbers, 4 * count))
            call.write(numbers, struct.pack("<i", 9))
            return sum(found) + struct.unpack("<i", call.read(more, 4))[0]

        jdks = [{"jdk": os.environ.get("JDK25", "/usr/lib/jvm/java-25-openjdk-amd64")}]
        if os.environ.get("SEMERU25"):
            jdks.append({"jvm": "openj9", "jdk": os.environ["SEMERU25"]})
        for options in jdks:
            if not os.path.exists(options["jdk"]):
                continue
            with self.subTest(options):
                w = World()
                jvm = w.java(os.path.join(ROOT, "tests/guests/on25/classes"), "Foreign25", **options)
                NativeLibrary(jvm, "sums", functions={"sum": total, "fails": lambda call: call.set_errno(5)})
                w.run()
                self.assertTrue(said(jvm).endswith("\n8\n4\n109 9\n5\n"), jvm.console)

    def test_advice_about_memory_is_taken_as_by_glibc(self):
        # Lucene gives it for its mapped files: with 0.91 to 0.109 such a program stopped.
        told = "true true\n4096\n-1: 22 22\n" + "".join(f"{i}: 0 22\n" for i in range(4)) + "4: 0 0\n5: 22 22\n"
        jdks = [({"jdk": os.environ.get("JDK25", "/usr/lib/jvm/java-25-openjdk-amd64")}, told)]
        jdks.append(({"jvm": "openj9", "jdk": os.environ.get("SEMERU25", "")}, told))
        jdks.append(({"jdk": os.environ.get("JDK25_WINDOWS", "")}, "false false\n"))
        for options, expected in jdks:
            if not options["jdk"] or not os.path.exists(options["jdk"]):
                continue
            with self.subTest(options):
                w = World()
                jvm = w.java(os.path.join(ROOT, "tests/guests/on25/classes"), "Advises",
                             options=["--enable-native-access=ALL-UNNAMED"], **options)
                w.run()
                self.assertTrue(said(jvm).endswith(expected), jvm.console)

    def test_a_module_without_access_to_native_code_is_refused(self):
        jdks = [({"jdk": os.environ.get("JDK25", "/usr/lib/jvm/java-25-openjdk-amd64")}, "java.lang.System$1")]
        jdks.append(({"jvm": "openj9", "jdk": os.environ.get("SEMERU25", "")}, "java.lang.Access"))
        for options, by in jdks:
            if not options["jdk"] or not os.path.exists(options["jdk"]):
                continue
            with self.subTest(options):
                w = World()
                jvm = w.java(os.path.join(ROOT, "tests/guests/on25/classes"), "Advises",
                             options=["--illegal-native-access=deny"], **options)
                w.run()
                self.assertIn('java.lang.IllegalCallerException: Illegal native access from an unnamed module (', said(jvm))
                self.assertIn(f"at java.base/{by}.ensureNativeAccess(", said(jvm))
        # As a real JDK 21, which has no such option.
        with self.assertRaisesRegex(ValueError, "not modelled, or not an option of this JVM: --illegal-native-access=deny"):
            World().java(os.path.join(ROOT, "tests/guests/classes"), "Hello", options=["--illegal-native-access=deny"])

    def test_c_code_calls_java(self):
        def qsort(call, array, count, size, compare):
            items = [call.allocate(size) for _ in range(count)]
            for i, item in enumerate(items):
                call.write(item, call.read(array + i * size, size))
            for i in range(1, count):
                while i > 0 and (yield call.upcall(compare, items[i - 1], items[i])) > 0:
                    items[i - 1], items[i], i = items[i], items[i - 1], i - 1
            for i, item in enumerate(items):
                call.write(array + i * size, call.read(item, size))
                call.free(item)

        for options in jvms():
            with self.subTest(options):
                w, jvm = world("Upcalls", options=["--enable-preview"], **options)
                NativeLibrary(jvm, "c", functions={"qsort": qsort})
                w.run()
                self.assertTrue(said(jvm).endswith("[-1, 3, 4, 5] true\n"), jvm.console)

    def test_the_addresses_of_freed_upcall_stubs_are_given_out_again(self):
        # The last 1,024 freed keep theirs, so that a call of one is told of; a run stops at 65,536 addresses.
        w, jvm = world("StubsMany", arguments=["66000"], options=["--enable-preview"])
        w.run()
        self.assertTrue(said(jvm).endswith("66000 stubs at 1025 addresses\n"), jvm.console)
        w, jvm = world("StubsMany", arguments=["900"], options=["--enable-preview"])
        w.run()
        self.assertTrue(said(jvm).endswith("900 stubs at 900 addresses\n"), jvm.console)

    def test_a_c_function_that_is_not_built_in_stops_the_run(self):
        w, jvm = world("Upcalls", options=["--enable-preview"])
        with self.assertRaisesRegex(NotModelled, "qsort.*NativeLibrary"):
            w.run()

    def test_c_s_free_is_checked(self):
        w, jvm = world("Foreign", options=["--enable-preview"], arguments=["shapes", "again"])
        library(jvm)
        with self.assertRaises(NativeMemoryError) as e:
            w.run()
        self.assertIn("double free", str(e.exception))
        self.assertIn("free (C library)", str(e.exception))


if __name__ == "__main__":
    unittest.main()

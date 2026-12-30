"""Libraries of native methods whose code is the script's."""
import os
import unittest

from support import is_for_windows, said, world

import determino
from determino import JavaException, NativeLibrary, NativeMemoryError, NotModelled


class Library:
    """The library that the guest `Native` loads."""

    def __init__(self, jvm, name="native"):
        self.seen = []
        self.library = NativeLibrary(jvm, name, {
            "Native.open": self.open, "Native.close": lambda call, handle: call.free(handle), "Native.get": self.get,
            "Native.name(J)[B": lambda call, handle: b"by script", "Native.fill": self.fill, "Native.sum": self.sum,
            "Native.describe": self.describe})

    def open(self, call, size, name):
        self.seen.append((size, name, call.receiver, call.thread.name))
        handle = call.allocate(size)
        call.write(handle, (7).to_bytes(8, "little") + (2 ** 40).to_bytes(8, "little"))
        return handle

    def get(self, call, handle, at):
        if at > 1:
            raise JavaException("Native$NativeException", f"no element {at}")
        return int.from_bytes(call.read(handle + 8 * at, 8), "little")

    def fill(self, call, into, start, scale, loud):
        self.seen.append((call.read_array(into), scale, loud))
        call.write_array(into, bytes([5, 6, 7]), start)
        return -3

    def sum(self, call, direct):
        data = call.read(direct.address, 8)
        return int.from_bytes(data[:4], "little") + int.from_bytes(data[4:], "little")

    def describe(self, call, other, c, f):
        self.seen.append((determino.class_name(call.receiver), other, c, f))
        return f"{c} {f}"


SAID = """'byte[] Native.name(long)'
1099511627776 by script
Native$NativeException: no element 9 from get
-3 0 5 7
42
x 0.5
true
"""


class NativeLibraries(unittest.TestCase):
    def test_a_program_calls_functions_of_the_script(self):
        for jvm_kind in ["hotspot", "openj9"] if os.environ.get("SEMERU21") else ["hotspot"]:
            with self.subTest(jvm_kind):
                options = {"jvm": "openj9", "jdk": os.environ["SEMERU21"]} if jvm_kind == "openj9" else {}
                w, jvm = world("Native", **options)
                library = Library(jvm)
                w.run()
                first, rest = said(jvm).split("\n", 1)
                self.assertEqual(rest, SAID.split("\n", 1)[1])
                self.assertIn("name", first)
                self.assertEqual(library.seen, [(16, "first", None, "main"), (b"\0\0\0\0", 2.5, True), ("Native", None, "x", 0.5)])

    def test_a_library_can_be_a_file_with_a_random_name(self):
        end = "dll" if is_for_windows() else "so"
        w, jvm = world("Native", arguments=["C:\\tmp\\native-123.dll" if is_for_windows() else "/tmp/native-123.so"])
        Library(jvm, f"native-*.{end}")
        w.run()
        self.assertIn("by script", jvm.console)

    def test_another_thread_frees_a_block_while_native_code_uses_it(self):
        w, jvm = world("Native", arguments=["native", "again"])
        Library(jvm)
        reader = jvm.main.until("Native.get").until("Native.get", next_hit=True).until("Native.get", next_hit=True)
        call = reader.native_call
        self.assertEqual((call.method, call.arguments[1]), ("get", 0))
        self.assertEqual(call.read(call.arguments[0], 8)[0], 7)
        w.run(hold=reader, until="Native.close")
        w.run(hold=reader)
        with self.assertRaisesRegex(NativeMemoryError, r"use after free: load of 8 bytes[^$]*at Native.get[^$]*freed by thread closer"):
            call.read(call.arguments[0], 8)

    def test_the_library_is_there_again_after_a_power_failure(self):
        w, jvm = world("Native")
        Library(jvm)
        jvm.main.until("Native.get")
        jvm.fail_power()
        w.run()
        self.assertTrue(said(jvm).endswith(SAID.split("\n", 1)[1]), jvm.console)

    def test_wrong_results_and_missing_functions_are_told(self):
        w, jvm = world("Native")
        library = NativeLibrary(jvm, "native")
        with self.assertRaisesRegex(NotModelled, r"Native.open\(ILjava/lang/String;\)J"):
            w.run()
        library.methods["Native.open"] = lambda call, size, name: "text"
        with self.assertRaisesRegex(ValueError, "the result of Native.open is long, cannot be a text"):
            w.run()
        library.methods["Native.open"] = lambda call, size, name: call.free(call.allocate(8) + 4)
        with self.assertRaisesRegex(NativeMemoryError, "invalid free"):
            w.run()

    def test_a_copy_uses_the_same_functions(self):
        w, jvm = world("Native")
        Library(jvm)
        w.run_to("Native.fill")
        other = w.copy()
        other.run()
        w.run()
        self.assertEqual(other.machines[0].console, jvm.console)


if __name__ == "__main__":
    unittest.main()

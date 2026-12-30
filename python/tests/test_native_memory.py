"""Memory outside the heap: its blocks, wrong uses of it, and the points for it."""
import unittest

from support import world, is_for_windows

import determino
from determino import NativeMemoryError


class NativeMemory(unittest.TestCase):
    def test_a_use_after_free_says_where_the_block_came_from_and_went(self):
        w, jvm = world("OffHeap", arguments=["load after free"])
        with self.assertRaises(NativeMemoryError) as raised:
            w.run()
        self.assertRegex(str(raised.exception), r"^native memory error: use after free: load of 4 bytes at \d+, offset 4 in the "
                         r"block of 24 bytes at \d+\n  by thread main\n    at OffHeap.main\(")
        self.assertNotIsInstance(raised.exception, determino.NotModelled)
        [error] = jvm.native_memory_errors
        self.assertEqual((error.error, error.access, error.size, error.site.thread), ("use after free", "load", 4, "main"))
        self.assertEqual((error.block.size, error.block.mapped, error.address - error.block.address), (24, False, 4))
        self.assertRegex(error.block.allocated.calls[-1], "^OffHeap.main")
        self.assertTrue(any(c.startswith("OffHeap.free") for c in error.block.freed.calls))
        self.assertNotIn(error.block.address, [b.address for b in jvm.native_blocks])

    def test_compiled_code_finds_a_use_after_free_too(self):
        for jvm in ("hotspot",) if is_for_windows() else ("hotspot", "openj9"):
            for arguments, does, method in (([], "load", "reads"), (["write"], "store", "writes")):
                with self.subTest(jvm=jvm, does=does):
                    w, m = world("ReadsFreed", arguments=arguments, jvm=jvm)
                    w.run(until=determino.returns(f"ReadsFreed.{method}"))
                    m.compile(f"ReadsFreed.{method}")
                    with self.assertRaisesRegex(NativeMemoryError, f"use after free: {does} of 4 bytes"):
                        w.run()
                    [error] = m.native_memory_errors
                    self.assertTrue(any(c.startswith(f"ReadsFreed.{method}") for c in error.site.calls), error.site.calls)

    def test_a_run_that_only_reports_goes_on(self):
        w, jvm = world("OffHeap", arguments=["double free"])
        jvm.check_native_memory(on_error="report")
        w.run()
        self.assertEqual(jvm.console.strip(), "freed")
        self.assertEqual([e.error for e in jvm.native_memory_errors], ["double free"])
        # A call replaces the whole setting.
        w, jvm = world("OffHeap", arguments=["double free"])
        jvm.check_native_memory(on_error="report")
        jvm.check_native_memory()
        self.assertRaises(NativeMemoryError, w.run)
        self.assertRaises(ValueError, jvm.check_native_memory, on_error="ignore")

    def test_an_address_can_be_given_out_again_and_unwritten_bytes_be_found(self):
        w, jvm = world("OffHeap", arguments=["stale"])
        jvm.check_native_memory(reuse_addresses=True)
        w.run()
        self.assertEqual(jvm.console.strip(), "true 42")
        w, jvm = world("OffHeap", arguments=["unwritten"])
        jvm.check_native_memory(uninitialized_reads=True)
        with self.assertRaisesRegex(NativeMemoryError, "uninitialized read: load of 4 bytes"):
            w.run()

    def test_a_script_stops_before_a_block_is_allocated_used_and_freed(self):
        w, jvm = world("OffHeap", arguments=["right"])
        w.run(until=determino.allocates_memory(24))
        self.assertNotIn(24, [b.size for b in jvm.native_blocks])
        [main] = [t for t in jvm.threads if t.name == "main"]
        main.until("OffHeap.main:43")
        [block] = [b for b in jvm.native_blocks if b.size == 24]
        self.assertEqual((block.allocated.thread, block.freed), ("main", None))
        main.until(determino.uses_memory(block.address))
        self.assertIn(str(block.address), main.next_step)
        main.until(determino.frees_memory())
        self.assertRegex(jvm.look("native"), r"process 0/0: \d+ blocks, \d+ bytes\n +address +bytes  allocated\n")


if __name__ == "__main__":
    unittest.main()

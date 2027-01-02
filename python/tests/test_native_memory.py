"""Memory outside the heap: its blocks, wrong uses of it, and the points for it."""
import unittest

from support import world, is_for_linux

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

    def test_only_the_last_freed_blocks_stay_known(self):
        blocks = "machines/0/processes/0/program/Jvm/native/blocks"
        pages = "machines/0/processes/0/memory/space/own/pages"
        w, jvm = world("FreesMany", arguments=["6000", "last"])
        with self.assertRaisesRegex(NativeMemoryError, r"use after free: load of 4 bytes at \d+, offset 0 in the block of 4096 bytes"):
            w.run()
        self.assertTrue(any(c.startswith("FreesMany.main") for c in jvm.native_memory_errors[0].block.freed.calls))
        # Each block had a page of its own: those of the forgotten ones are gone too.
        self.assertEqual(w.state(blocks, depth=0), {"...": "4096 entries"})
        self.assertLess(int(w.state(pages, depth=0)["..."].split()[0]), 4500)
        w, jvm = world("FreesMany", arguments=["6000"])
        with self.assertRaisesRegex(NativeMemoryError, r"out of bounds: load of 4 bytes at \d+, in no block"):
            w.run()
        w, jvm = world("FreesMany", arguments=["3000"])
        self.assertRaisesRegex(NativeMemoryError, "use after free", w.run)
        self.assertEqual(w.state(blocks, depth=0), {"...": "3000 entries"})

    def test_compiled_code_finds_a_use_after_free_too(self):
        for jvm in ("hotspot", "openj9") if is_for_linux() else ("hotspot",):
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
        w, jvm = world("OffHeap", arguments=["loads after free"])
        jvm.check_native_memory(on_error="report")
        w.run()
        loop, single = jvm.native_memory_errors
        self.assertEqual((loop.occurrences, single.occurrences), (6, 1))
        self.assertEqual((loop.address, single.address), (loop.block.address, loop.block.address))
        self.assertRegex(str(loop), r"^native memory error: use after free: load of 4 bytes at \d+, offset 0 in the block of 24 bytes")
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

    def test_an_access_outside_an_array_names_the_array(self):
        w, jvm = world("ArrayEnd", arguments=["3"])
        w.run()
        self.assertEqual(jvm.console.strip(), "4")
        w, _ = world("ArrayEnd", arguments=["4"])
        with self.assertRaisesRegex(NativeMemoryError, r"out of bounds: access of 4 bytes at offset 32 in int\[4\]@\d+, whose elements are at offsets 16 to 31$"):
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

    def test_a_script_collects_an_owner_that_a_method_no_longer_needs(self):
        w, jvm = world("Unfenced", arguments=["inLoop"], gc=True)
        main = jvm.main.until("Unfenced.run")
        # An owner whose method uses a raw address, at a place where compiled code can stop.
        main.until("Unfenced$Page.inLoop").until(determino.dead_local("Unfenced$Page"))
        self.assertEqual({i.safepoint for i in main.dead_locals if "$Page" in i.method}, {"uncommon trap"})
        main.step().until(determino.dead_local("Unfenced$Page"))
        local, = [i for i in main.dead_locals if i.method.startswith("Unfenced$Page.inLoop")]
        self.assertEqual((local.name, local.safepoint), ("this", "loop back edge"))
        self.assertIn("safepoint: loop back edge", repr(local))
        address = local.object.address
        jvm.flush_stores()
        for local in main.dead_locals:
            main.clear_local(local)
        jvm.collect()
        w.run_to(determino.frees_memory(address), hold=main).step(100)
        with self.assertRaisesRegex(determino.NativeMemoryError, "use after free: load of 8 bytes"):
            w.run()


if __name__ == "__main__":
    unittest.main()

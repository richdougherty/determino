//! What a copy of a memory costs. A debugger keeps copies of worlds to go back to, and a script branches from them.

use determino_memory::{arm::Known, Memory, Order::*};
use std::alloc::{GlobalAlloc, Layout, System};
use std::cell::Cell;

thread_local!(static ASKED: Cell<usize> = const { Cell::new(0) });

struct Counts;

// SAFETY: the system's allocator does it all.
unsafe impl GlobalAlloc for Counts {
    unsafe fn alloc(&self, layout: Layout) -> *mut u8 {
        let _ = ASKED.try_with(|n| n.set(n.get() + layout.size()));
        unsafe { System.alloc(layout) }
    }

    unsafe fn dealloc(&self, at: *mut u8, layout: Layout) {
        unsafe { System.dealloc(at, layout) }
    }
}

#[global_allocator]
static COUNTS: Counts = Counts;

/// The bytes that are asked for.
fn asked<T>(f: impl FnOnce() -> T) -> (T, usize) {
    let before = ASKED.get();
    let t = f();
    (t, ASKED.get() - before)
}

#[test]
fn a_copy_and_a_store_to_it_cost_little_however_much_was_stored() {
    const CELLS: u64 = 100_000;
    for name in ["x86", "views", "jam", "arm", "riscv", "power"] {
        let mut m = Memory::named(name).unwrap();
        m.begin(0, 1);
        let store = |m: &mut Memory, at: u64, v: i64| match name {
            "x86" | "views" | "jam" => m.store(0, at, 8, v, Plain),
            _ => m.write(0, at, 8, v, Plain, Known::default(), Known::default(), 0),
        };
        for i in 0..CELLS {
            store(&mut m, 4096 + 8 * i, 1);
            if name == "x86" {
                m.settle();
            }
        }
        let (mut copy, copied) = asked(|| m.clone());
        assert!(copied < CELLS as usize, "{name}: {copied} bytes for a copy");
        let ((), stored) = asked(|| store(&mut copy, 4096, 2));
        assert!(stored < CELLS as usize, "{name}: {stored} bytes for a store");
    }
}

use super::*;
use crate::views::{later, Part, View};
use std::collections::BTreeSet;
use Order::*;

// Neighbours in one cell, as two int fields are: nothing here may depend on that.
const X: u64 = 8;
const Y: u64 = 12;
const Z: u64 = 16;
const W: u64 = 20;

/// And two more that only read.
fn two_threads() -> Memory {
    let mut m = Memory::views();
    (1..4).for_each(|t| m.begin(0, t));
    m
}

/// What memory has for a reference to there.
fn reference_to(at: u64) -> i64 {
    (at >> REFERENCE_SHIFT) as i64
}

#[test]
fn what_was_stored_before_a_second_thread_began_leaves_nothing_older() {
    let mut m = Memory::views();
    m.store(0, X, 4, 1, Plain);
    m.store(0, X, 4, 2, Plain);
    m.begin(0, 1);
    assert_eq!((m.older(1, X, 4, Plain, 0), m.load(1, X, 4, Plain, 0, true, 0)), (0, 2));
}

#[test]
fn after_settling_all_see_the_last_values_and_from_there_on_older_ones_again() {
    let mut m = two_threads();
    m.store(0, X, 4, 1, Plain);
    m.store_fence(0, Stays::Stores);
    m.remember(0);
    m.store(0, Y, 4, 1, Volatile);
    assert_eq!((m.older(1, X, 4, Plain, 0), m.older(1, Y, 4, Plain, 0)), (1, 1));
    m.settle();
    assert_eq!((m.older(1, X, 4, Plain, 0), m.load(1, X, 4, Plain, 0, true, 0)), (0, 1));
    assert_eq!((m.older(1, Y, 4, Plain, 0), m.load(1, Y, 4, Plain, 0, true, 0)), (0, 1));
    m.store(0, X, 4, 2, Plain);
    assert_eq!((m.older(1, X, 4, Plain, 0), m.load(1, X, 4, Plain, 0, true, 1)), (1, 1));
    // An initialization that was going on ends as it would have.
    m.publish(0);
    assert_eq!(m.older(1, X, 4, Plain, 0), 0);
}

#[test]
fn what_a_debugger_stores_is_there_for_all_and_nothing_older() {
    for name in ["plain", "views", "jam", "arm", "riscv", "power"] {
        let mut m = Memory::named(name).unwrap();
        (1..4).for_each(|t| m.begin(0, t));
        m.write(0, X, 4, 1, Plain, Known::default(), Known::default(), 0);
        m.debugger_stores(X, &5u32.to_le_bytes());
        for t in 0..3 {
            for way in 0..m.ways_to_load(t, X, 4, Plain, 0, Known::default()) {
                let got = m.clone().read(t, X, 4, Plain, 0, false, Known::default(), way).0;
                assert_eq!(got, 5, "thread {t}, way {way} on {name}");
            }
        }
    }
}

#[test]
fn who_makes_another_thread_stand_still_has_it_see_what_was_stored_and_sees_what_it_stored() {
    for mut m in [Memory::views(), Memory::named("arm").unwrap()] {
        (1..4).for_each(|t| m.begin(0, t));
        m.write(0, X, 4, 1, Plain, Known::default(), Known::default(), 0);
        m.write(1, Y, 4, 1, Plain, Known::default(), Known::default(), 0);
        let ways = |m: &Memory, t, at| m.ways_to_load(t, at, 4, Plain, 0, Known::default());
        assert_eq!((ways(&m, 1, X), ways(&m, 0, Y), ways(&m, 2, X)), (2, 2, 2));
        m.synchronize_threads(0, 1);
        assert_eq!((ways(&m, 1, X), ways(&m, 0, Y), ways(&m, 2, X)), (1, 1, 2));
    }
}

#[test]
fn settling_store_buffers_is_draining_them_all() {
    let mut m = Memory::x86();
    m.store(0, X, 4, 1, Plain);
    m.store(0, X, 4, 2, Plain);
    m.store(1, Y, 4, 3, Plain);
    let mut drained = m.clone();
    [0, 0, 1].into_iter().for_each(|t| _ = drained.drain(t));
    m.settle();
    assert_eq!(m, drained);
}

#[test]
fn a_plain_flag_doesnt_bring_what_was_stored_before_it_and_a_volatile_one_does() {
    for (order, older) in [(Plain, 1), (AcquireRelease, 0), (Volatile, 0)] {
        let mut m = two_threads();
        m.store(0, X, 4, 1, Plain);
        m.store(0, Y, 4, 1, order);
        assert_eq!(m.load(1, Y, 4, order, 0, true, 0), 1);
        assert_eq!(m.older(1, X, 4, Plain, 0), older, "{order:?}");
    }
}

/// Thread 1 sees the last of the stores to Z by an acquiring load. Can it still see the first word as it was?
fn sees_after(m: &mut Memory, x: u64) -> bool {
    assert_eq!(m.load(1, Z, 4, AcquireRelease, 0, false, 0), 1);
    m.older(1, x, 4, Volatile, 0) == 0
}

#[test]
fn a_plain_store_stays_behind_a_volatile_load_or_a_swap_and_so_behind_a_volatile_store_before_that() {
    for swaps in [true, false] {
        let mut m = two_threads();
        m.store(0, W, 4, 1, Plain);
        m.store(0, X, 4, 1, Volatile);
        if swaps {
            assert_eq!(m.swap(0, Y, 4, 0, 1), 0);
        } else {
            m.load(0, Y, 4, Volatile, 0, false, 0);
        }
        m.store(0, Z, 4, 1, Plain);
        let mut other = m.clone();
        assert!(sees_after(&mut m, X), "swaps: {swaps}");
        assert!(sees_after(&mut other, W), "swaps: {swaps}");
    }
}

#[test]
fn a_plain_store_stays_behind_what_an_acquiring_load_read() {
    let mut m = two_threads();
    m.store(2, X, 4, 1, Plain);
    m.store(2, Y, 4, 1, AcquireRelease);
    assert_eq!(m.load(0, Y, 4, AcquireRelease, 0, false, 0), 1);
    m.store(0, Z, 4, 1, Plain);
    assert!(sees_after(&mut m.clone(), Y));
    assert!(sees_after(&mut m, X));
}

#[test]
fn a_plain_store_can_be_seen_before_earlier_ones_that_nothing_holds_back() {
    // Straight after a volatile store; after a volatile load, but with the other store plain; after a swap, whose own
    // store can come later than its load.
    let mut m = two_threads();
    m.store(0, X, 4, 1, Volatile);
    m.store(0, Z, 4, 1, Plain);
    assert!(!sees_after(&mut m, X));
    let mut m = two_threads();
    m.store(0, X, 4, 1, Plain);
    m.load(0, Y, 4, Volatile, 0, false, 0);
    m.store(0, Z, 4, 1, Plain);
    assert!(!sees_after(&mut m, X));
    let mut m = two_threads();
    m.swap(0, X, 4, 0, 1);
    m.store(0, Z, 4, 1, Plain);
    assert!(!sees_after(&mut m, X));
}

#[test]
fn the_end_of_an_initialization_shows_what_it_did_and_nothing_from_before() {
    let mut m = two_threads();
    m.store(0, X, 4, 1, Plain);
    m.remember(0);
    m.store(0, Y, 4, 1, Plain);
    m.publish(0);
    assert_eq!((m.older(1, X, 4, Plain, 0), m.older(1, Y, 4, Plain, 0)), (1, 0));
}

#[test]
fn a_word_never_goes_back() {
    let mut m = two_threads();
    m.store(0, X, 4, 1, Plain);
    m.store(0, X, 4, 2, Plain);
    assert_eq!(m.older(1, X, 4, Plain, 0), 2);
    assert_eq!(m.load(1, X, 4, Plain, 0, true, 1), 1);
    assert_eq!(m.older(1, X, 4, Plain, 0), 1);
    assert_eq!(m.older(0, X, 4, Plain, 0), 0);
}

#[test]
fn volatile_stores_are_seen_in_one_order_by_two_readers() {
    // Independent reads of independent writes: thread 2 sees X and not Y, thread 3 sees Y; then it sees X too.
    let mut m = two_threads();
    m.store(0, X, 4, 1, Volatile);
    m.store(1, Y, 4, 1, Volatile);
    assert_eq!(m.load(2, X, 4, Volatile, 0, true, 0), 1);
    assert_eq!(m.load(2, Y, 4, Volatile, 0, true, 1), 0);
    assert_eq!(m.load(3, Y, 4, Volatile, 0, true, 0), 1);
    assert_eq!(m.older(3, X, 4, Volatile, 0), 0);
    // With acquire and release alone nobody has to agree.
    let mut m = two_threads();
    m.store(0, X, 4, 1, AcquireRelease);
    m.store(1, Y, 4, 1, AcquireRelease);
    m.load(2, X, 4, AcquireRelease, 0, true, 0);
    m.load(2, Y, 4, AcquireRelease, 0, true, 1);
    m.load(3, Y, 4, AcquireRelease, 0, true, 0);
    assert_eq!(m.older(3, X, 4, AcquireRelease, 0), 1);
}

/// What each thread's loads give, and what is there at the end, in all interleavings and with all older values.
/// A thread's program: an address, how many bytes, and what is stored there, or nothing for a load. All volatile.
fn outcomes(memory: Memory, threads: &[Vec<(u64, u8, Option<i64>)>]) -> BTreeSet<Vec<i64>> {
    let mut m = memory;
    (1..threads.len() as u32).for_each(|t| m.begin(0, t));
    let mut out = BTreeSet::new();
    let mut to_do = vec![(m, vec![0; threads.len()], vec![vec![]; threads.len()])];
    while let Some((m, at, seen)) = to_do.pop() {
        let mut over = true;
        for (t, ops) in threads.iter().enumerate() {
            let Some((a, size, stored)) = ops.get(at[t]) else { continue };
            over = false;
            let last = if stored.is_some() { 0 } else { m.older(t as u32, *a, *size, Volatile, 0) };
            for older in 0..=last {
                let (mut m, mut at, mut seen) = (m.clone(), at.clone(), seen.clone());
                at[t] += 1;
                match stored {
                    Some(v) => m.store(t as u32, *a, *size, *v, Volatile),
                    None => seen[t].push(m.load(t as u32, *a, *size, Volatile, 0, false, older)),
                }
                to_do.push((m, at, seen));
            }
        }
        if over {
            out.insert(seen.into_iter().flatten().chain([m.at(X, 8)]).collect());
        }
    }
    out
}

/// Every program of so many threads with so many accesses each to these places.
fn volatile_alone(threads: usize, each: usize, places: &[(u64, u8)]) {
    let kinds = 2 * places.len();
    for program in 0..kinds.pow((threads * each) as u32) {
        let access = |n: usize| {
            let kind = program / kinds.pow(n as u32) % kinds;
            let (at, size) = places[kind / 2];
            // Each store is of a number that none of the others has, in each of its halves.
            (at, size, (!kind.is_multiple_of(2)).then_some((n as i64 + 1) * 0x1_0000_0001))
        };
        let ops: Vec<Vec<_>> = (0..threads).map(|t| (t * each..(t + 1) * each).map(access).collect()).collect();
        assert_eq!(outcomes(Memory::views(), &ops), outcomes(Memory::plain(), &ops), "{ops:?}");
    }
}

#[test]
fn all_programs_of_two_threads_with_three_volatile_accesses_each_are_as_on_plain_memory() {
    volatile_alone(2, 3, &[(X, 4), (Y, 4)]);
}

#[test]
fn all_programs_of_three_threads_with_two_volatile_accesses_each_are_as_on_plain_memory() {
    volatile_alone(3, 2, &[(X, 4), (Y, 4)]);
}

#[test]
fn all_programs_of_two_threads_with_two_volatile_accesses_each_to_halves_and_whole_are_as_on_plain_memory() {
    volatile_alone(2, 2, &[(X, 4), (Y, 4), (X, 8)]);
}

#[test]
fn all_programs_of_three_threads_with_one_volatile_access_each_to_halves_and_whole_are_as_on_plain_memory() {
    volatile_alone(3, 1, &[(X, 4), (Y, 4), (X, 8)]);
}

#[test]
fn who_sees_a_half_of_a_release_store_sees_what_came_before_it() {
    let mut m = two_threads();
    m.store(0, 16, 1, 7, Plain);
    m.store(0, X, 8, 0x1_0000_0001, AcquireRelease);
    assert_eq!(m.older(1, 16, 1, Plain, 0), 1);
    assert_eq!(m.load(1, Y, 4, AcquireRelease, 0, false, 0), 1);
    assert_eq!(m.older(1, 16, 1, Plain, 0), 0);
}

#[test]
fn a_load_never_sees_a_part_of_a_store() {
    let mut m = two_threads();
    m.store(0, X, 8, 0x1_0000_0001, Plain);
    m.store(0, X, 8, 0x2_0000_0002, Plain);
    let all: Vec<i64> = (0..=m.older(1, X, 8, Plain, 0)).map(|n| m.clone().load(1, X, 8, Plain, 0, false, n)).collect();
    assert_eq!(all, [0x2_0000_0002, 0x1_0000_0001, 0]);
    // Who has seen a half of the last sees the last if it loads the whole; the other half alone may be older.
    assert_eq!(m.load(1, Y, 4, Plain, 0, false, 0), 2);
    assert_eq!((m.older(1, X, 8, Plain, 0), m.older(1, X, 4, Plain, 0)), (0, 2));
}

#[test]
fn a_load_of_two_halves_can_see_the_one_new_and_the_other_old() {
    let mut m = two_threads();
    m.store(0, X, 4, 1, Plain);
    m.store(2, Y, 4, 2, Plain);
    let all: Vec<i64> = (0..=m.older(1, X, 8, Plain, 0)).map(|n| m.clone().load(1, X, 8, Plain, 0, false, n)).collect();
    assert_eq!(all, [0x2_0000_0001, 1, 0]);
}

#[test]
fn a_store_to_one_byte_leaves_its_neighbour_as_old_as_it_was() {
    // Store buffering between the bytes of one cell.
    let mut m = two_threads();
    m.store(0, X, 1, 1, Plain);
    m.store(1, X + 1, 1, 1, Plain);
    assert_eq!((m.older(0, X + 1, 1, Plain, 0), m.older(1, X, 1, Plain, 0)), (1, 1));
    assert_eq!((m.older(0, X, 1, Plain, 0), m.at(X, 8)), (0, 0x101));
}

#[test]
fn many_bytes_at_once_are_what_each_is_by_itself() {
    for mut m in [Memory::plain(), Memory::x86()] {
        // Across two pages, and past the last byte that was ever stored.
        let at = 4096 - 8;
        m.store(0, at, 8, 0x0807_0605_0403_0201, Plain);
        m.store(0, at + 8, 4, 0x0c0b_0a09, Plain);
        m.drain(0);
        m.store(0, at + 2, 4, -1, Plain);
        m.store(0, at + 4, 1, 0x55, Plain);
        m.store(0, at + 14, 8, 7, Plain);
        for t in 0..2 {
            for (from, count) in [(at - 3, 30), (at + 3, 2), (at + 17, 4), (at + 5, 0)] {
                let each: Vec<u8> = (from..from + count).map(|a| m.latest_value(t, a, 1) as u8).collect();
                assert_eq!(m.latest_bytes(t, from, count as usize), each, "thread {t}, {count} from {from}");
            }
        }
    }
}

/// A point or a report may look where the thread itself couldn't load yet.
#[test]
fn a_number_is_made_of_all_stores_that_have_a_part_of_it() {
    for mut m in [Memory::plain(), Memory::x86(), Memory::s390x()] {
        m.store(0, X, 8, 0x0807_0605_0403_0201, Plain);
        m.drain(0);
        m.store(0, X + 1, 1, 0x55, Plain);
        m.store(0, X + 2, 4, -2, Plain);
        m.store(0, X + 3, 1, 0x66, Plain);
        for t in 0..2 {
            for (size, places) in [(2, 7), (4, 5), (8, 1)] {
                for a in X..X + places {
                    let each: Vec<u8> = (a..a + size).map(|a| m.latest_value(t, a, 1) as u8).collect();
                    let whole = m.latest_value(t, a, size as u8);
                    assert_eq!(m.byte_order().bytes(whole, size as usize), each, "thread {t}, {size} from {a}");
                    assert_eq!(whole as u64 & !low(size as u8), 0, "without a sign");
                }
            }
        }
    }
    // What another thread sees is the same as before.
    let mut m = Memory::x86();
    m.store(0, X, 4, 0x1122_3344, Plain);
    m.drain(0);
    m.store(0, X + 1, 1, 0x55, Plain);
    assert!(!m.can_load_unsplit(0, X, 4));
    assert_eq!([0, 1].map(|t| m.latest_value(t, X, 4)), [0x1122_5544, 0x1122_3344]);
}

#[test]
fn a_load_that_a_waiting_store_has_only_a_part_of_waits_for_it() {
    let mut m = Memory::x86();
    m.store(0, X, 8, -2, Plain);
    assert!(m.can_load_unsplit(0, Y, 4) && m.can_load_unsplit(0, X + 3, 1));
    assert_eq!((m.latest_value(0, Y, 4), m.latest_value(0, X, 1), m.latest_value(1, X, 8)), (0xffff_ffff, 0xfe, 0));
    m.store(0, Y, 2, 5, Plain);
    assert!(
        !m.can_load_unsplit(0, X, 8)
            && !m.can_load_unsplit(0, Y, 4)
            && m.can_load_unsplit(0, X, 4)
            && m.can_load_unsplit(0, Y, 2)
            && m.can_load_unsplit(1, X, 8)
    );
    m.drain(0);
    assert!(!m.can_load_unsplit(0, X, 8));
    m.drain(0);
    assert!(m.can_load_unsplit(0, X, 8));
    assert_eq!(m.latest_value(0, Y, 4), 0xffff_0005);
}

/// z/Architecture's Principles of Operation: a processor fetches nothing from a place until its own stores to it are done.
#[test]
fn on_s390x_a_load_waits_for_all_of_its_own_stores_to_that_place() {
    let mut m = Memory::s390x();
    m.begin(0, 1);
    m.store(0, X, 4, 1, Plain);
    m.store(1, Y, 4, 1, Plain);
    // Each can still miss the other's store, unless it first looks at its own.
    assert!(m.can_load_unsplit(0, Y, 4) && m.can_load_unsplit(1, X, 4));
    assert_eq!((m.latest_value(0, Y, 4), m.latest_value(1, X, 4)), (0, 0));
    assert!(!m.can_load_unsplit(0, X, 4) && !m.can_load_unsplit(0, X + 3, 1) && !m.can_load_unsplit(1, Y, 4));
    m.drain(0);
    assert!(m.can_load_unsplit(0, X, 4));
    assert_eq!((m.latest_value(0, X, 4), m.latest_value(1, X, 4)), (1, 1));
}

#[test]
fn s390x_has_the_highest_byte_first() {
    let mut m = Memory::s390x();
    m.store(0, X, 8, 0x0102_0304_0506_0708, Plain);
    m.drain(0);
    assert_eq!((m.at(X, 1), m.at(X + 6, 2), m.at(X, 4), m.at(X, 8)), (1, 0x708, 0x0102_0304, 0x0102_0304_0506_0708));
    m.store(0, X + 7, 1, 9, Plain);
    m.drain(0);
    assert_eq!(m.at(X, 8), 0x0102_0304_0506_0709);
}

#[test]
fn a_volatile_store_after_another_to_its_word_comes_after_what_that_one_came_after() {
    let mut m = two_threads();
    m.store(0, X, 4, 1, Volatile);
    m.store(0, Y, 4, 1, Volatile);
    m.store(1, Y, 4, 2, Volatile);
    assert_eq!((m.older(1, X, 4, Volatile, 0), m.older(1, X, 4, Plain, 0)), (0, 1));
}

#[test]
fn a_volatile_load_can_come_before_what_another_thread_did_before_its_own() {
    // Thread 1 has seen, plainly, what thread 0 did last; its volatile load may still have come first.
    let mut m = two_threads();
    m.store(0, X, 4, 1, Volatile);
    m.load(0, Y, 4, Volatile, 0, true, 0);
    m.store(0, 16, 4, 1, Plain);
    assert_eq!(m.load(1, 16, 4, Plain, 0, true, 0), 1);
    assert_eq!(m.older(1, X, 4, Volatile, 0), 1);
}

#[test]
fn volatile_accesses_agree_about_each_other_and_say_nothing_of_plain_data() {
    let mut m = two_threads();
    m.store(0, Y, 4, 1, Volatile);
    m.store(0, X, 4, 1, Plain); // after the volatile store: whoever sees that hasn't seen this
    m.load(0, Y, 4, Volatile, 0, true, 0);
    assert_eq!(m.load(1, Y, 4, Volatile, 0, true, 0), 1);
    assert_eq!(m.older(1, X, 4, Plain, 0), 1);
}

#[test]
fn volatile_store_and_load_in_each_of_two_threads_leave_no_two_zeros() {
    let mut m = two_threads();
    m.store(0, X, 4, 1, Volatile);
    m.store(1, Y, 4, 1, Volatile);
    assert_eq!(m.load(0, Y, 4, Volatile, 0, true, 1), 0);
    assert_eq!(m.older(1, X, 4, Volatile, 0), 0);
    // The same if one of them has a plain store and load with a full fence between.
    let mut m = two_threads();
    m.store(0, X, 4, 1, Volatile);
    m.store(1, Y, 4, 1, Plain);
    assert_eq!(m.load(0, Y, 4, Volatile, 0, true, 1), 0);
    m.fence(1);
    assert_eq!(m.older(1, X, 4, Plain, 0), 0);
}

#[test]
fn a_fence_between_each_threads_store_and_load_leaves_no_two_zeros() {
    let mut m = two_threads();
    m.store(0, X, 4, 1, Plain);
    m.store(1, Y, 4, 1, Plain);
    assert_eq!((m.older(0, Y, 4, Plain, 0), m.older(1, X, 4, Plain, 0)), (1, 1));
    m.fence(0);
    assert_eq!(m.load(0, Y, 4, Plain, 0, true, 1), 0);
    m.fence(1);
    assert_eq!(m.older(1, X, 4, Plain, 0), 0);
}

#[test]
fn an_object_is_seen_whole_through_its_reference_if_a_store_fence_came_before() {
    for fence in [false, true] {
        let mut m = two_threads();
        m.store(0, 40, 4, 7, Plain); // a field of the object 9
        if fence {
            m.store_fence(0, Stays::Stores);
        }
        m.store(0, X, 4, 9, Plain);
        let object = reference_of(m.load(1, X, 4, Plain, 0, true, 0));
        assert_eq!(m.older(1, 40, 4, Plain, object), if fence { 0 } else { 1 });
        // Another way to the field than through the reference isn't ordered.
        assert_eq!(m.older(1, 40, 4, Plain, 0), 1);
    }
}

#[test]
fn a_lock_hands_over_what_was_seen_under_it() {
    let mut m = two_threads();
    m.store(0, X, 4, 1, Plain);
    m.release_key(0, Key::Lock(5));
    m.take(1, Key::Lock(6));
    assert_eq!(m.older(1, X, 4, Plain, 0), 1);
    m.take(1, Key::Lock(5));
    assert_eq!(m.older(1, X, 4, Plain, 0), 0);
}

/// Each volatile load walks all the places that are marked as volatile: they are none once nobody can be behind.
#[test]
fn memory_that_settled_has_no_marks_of_volatile_places() {
    for mut m in [Memory::views(), Memory::jam()] {
        m.begin(0, 1);
        (0..100).for_each(|n| m.store(1, X + 8 * n, 4, 1, Volatile));
        let marks = |m: &Memory| if let Backend::Views(v) = &m.backend { v.volatile.len() } else { unreachable!() };
        assert_eq!(marks(&m), 100);
        m.settle();
        assert_eq!(marks(&m), 0);
        // And volatile accesses have their order again from there: one of the two sees the other's store.
        m.store(1, X, 4, 2, Volatile);
        assert_eq!(m.load(1, Y, 4, Volatile, 0, false, 0), 0);
        m.store(0, Y, 4, 2, Volatile);
        assert_eq!(m.older(0, X, 4, Volatile, 0), 0);
    }
}

/// Two threads that both know a place already, so that there is a history of it.
#[test]
fn what_the_kernel_puts_somewhere_is_the_newest_there_for_every_thread_of_arm_and_power() {
    for name in ["arm", "power"] {
        let mut m = Memory::named(name).unwrap();
        (1..3).for_each(|t| m.begin(0, t));
        m.write(1, X, 4, 1, Plain, Known::default(), Known::default(), 0);
        m.store_by_kernel(X, &7i32.to_le_bytes(), Key::Told(0));
        assert_eq!(m.at(X, 4), 7);
        for t in 0..3 {
            let read = m.read(t, X, 4, Plain, 0, false, Known::default(), 0).0;
            assert_eq!((m.latest_value(t, X, 4), read), (7, 7), "{name}, {t}");
        }
    }
}

/// `write` to a file that the thread has mapped too: its own call is behind it when it looks there.
#[test]
fn what_a_threads_own_call_put_there_it_sees() {
    for name in ["views", "arm", "riscv", "power", "armv7"] {
        let (mut m, none) = (Memory::named(name).unwrap(), Known::default());
        (1..3).for_each(|t| m.begin(0, t));
        let x = m.space.map(determino_base::places::Place::Node(1), &[0; 8], None, true, (0, 8)).unwrap();
        m.write(1, x, 4, 1, Plain, none, none, 0);
        m.kernel_stores(Some(2), x, &7i32.to_le_bytes());
        for way in 0..m.ways_to_load(2, x, 4, Plain, 0, none) {
            assert_eq!(m.clone().read(2, x, 4, Plain, 0, false, none, way).0, 7, "{name}, {way}");
        }
    }
}

/// Processors keep the order through an object's reference; Java's rules have none for who reads that plainly.
#[test]
fn by_javas_rules_an_object_that_is_read_plainly_can_come_without_its_field() {
    let (element, field) = (Y, Z + 0x100);
    let olders = |name: &str, stored: Order, read: Order| {
        let (mut m, none) = (Memory::named(name).unwrap(), Known::default());
        (1..3).for_each(|t| m.begin(0, t));
        m.write(1, field, 4, 42, Plain, none, none, 0);
        m.write(1, element, 4, reference_to(field), stored, none, none, 0);
        let (item, known) = m.read(2, element, 4, read, 0, true, none, 0);
        let item = reference_of(item);
        assert_eq!(item, field as i64);
        m.ways_to_load(2, field, 4, Plain, item, known) - 1
    };
    assert_eq!(olders("jam", AcquireRelease, Plain), 1);
    assert_eq!(olders("views", AcquireRelease, Plain), 0);
    assert_eq!(olders("jam", AcquireRelease, AcquireRelease), 0);
    assert_eq!(olders("jam", Plain, AcquireRelease), 1);
    assert_eq!(olders("views", Plain, AcquireRelease), 1);
}

/// What a program's loads can give, in the order of its threads. An access is `x=1.rel`, `x.acq` or `x+1.rel` (a
/// compare-and-swap to one more, whose old value counts as loaded); without an ending it is plain. A word alone is a fence.
fn seen(memory: Memory, program: &str) -> BTreeSet<String> {
    let threads: Vec<Vec<&str>> = program.split('|').map(|t| t.split(';').map(str::trim).collect()).collect();
    let mut m = memory;
    (1..threads.len() as u32).for_each(|t| m.begin(0, t));
    let mut out = BTreeSet::new();
    let mut to_do = vec![(m, vec![0; threads.len()], vec![String::new(); threads.len()])];
    while let Some((m, at, seen)) = to_do.pop() {
        if at.iter().zip(&threads).all(|(at, ops)| *at == ops.len()) {
            out.insert(seen.concat());
        }
        for (t, ops) in threads.iter().enumerate().filter(|(t, ops)| at[*t] < ops.len()) {
            let (what, ending) = ops[at[t]].split_once('.').unwrap_or((ops[at[t]], ""));
            let a = if what.starts_with('x') { X } else { Y };
            let order = match ending {
                "" => Plain,
                "acq" | "rel" => AcquireRelease,
                _ => Volatile,
            };
            let (mut done, thread) = (vec![], t as u32);
            if let Some((_, v)) = what.split_once('=') {
                let mut m = m.clone();
                m.store(thread, a, 4, v.parse().unwrap(), order);
                done.push((m, None));
            } else if what.ends_with("+1") {
                let (mut m, was) = (m.clone(), m.at(a, 4));
                let order = match ending {
                    "" => Swaps::Plain,
                    "acq" => Swaps::Acquire,
                    "rel" => Swaps::Release,
                    _ => Swaps::Volatile,
                };
                m.swap_so(thread, &Swap { order, ..Swap::whole(a, 4, was, was + 1) }, 0);
                done.push((m, Some(was)));
            } else if what.len() > 1 {
                let mut m = m.clone();
                match what {
                    "full" => m.fence(thread),
                    "acquire" => m.load_fence(thread),
                    _ => m.store_fence(thread, Stays::All),
                }
                done.push((m, None));
            } else {
                for older in 0..=m.older(thread, a, 4, order, 0) {
                    let mut m = m.clone();
                    let v = m.load(thread, a, 4, order, 0, false, older);
                    done.push((m, Some(v)));
                }
            }
            for (m, v) in done {
                let (mut at, mut seen) = (at.clone(), seen.clone());
                at[t] += 1;
                seen[t].extend(v.map(|v| v.to_string()));
                to_do.push((m, at, seen));
            }
        }
    }
    out
}

/// What to expect was worked out beforehand from the rules in "A Formalization of Java's Concurrent Access Modes".
#[test]
fn small_programs_give_what_javas_access_modes_allow() {
    let programs = [
        // Is what was stored before the flag there for who sees the flag?
        ("x=1; y=1 | y; x", "10", true),
        ("x=1; y=1.rel | y; x", "10", true),
        ("x=1; y=1 | y.acq; x", "10", true),
        ("x=1; y=1.rel | y.acq; x", "10", false),
        ("x=1; y=1.vol | y.vol; x", "10", false),
        ("x=1; release; y=1 | y; acquire; x", "10", false),
        ("x=1; release; y=1 | y; x", "10", true),
        ("x=1; full; y=1 | y; full; x", "10", false),
        // A later plain store to the flag hands nothing over.
        ("x=1; y=1.rel; y=2 | y.acq; x", "20", true),
        // A flag set by a compare-and-swap, and one that is taken by it.
        ("x=1; y+1 | y.acq; x", "010", true),
        ("x=1; y+1.acq | y.acq; x", "010", true),
        ("x=1; y+1.rel | y.acq; x", "010", false),
        ("x=1; y+1.vol | y.acq; x", "010", false),
        ("x=1; y=1.rel | y+1; x", "10", true),
        ("x=1; y=1.rel | y+1.rel; x", "10", true),
        ("x=1; y=1.rel | y+1.acq; x", "10", false),
        ("x=1; y=1.rel | y+1.vol; x", "10", false),
        // Each stores, and then looks at the other's.
        ("x=1.rel; y.acq | y=1.rel; x.acq", "00", true),
        ("x=1.vol; y.vol | y=1.vol; x.vol", "00", false),
        ("x=1; full; y | y=1; full; x", "00", false),
        ("x=1; release; y | y=1; release; x", "00", true),
        // Two stores, seen in two orders.
        ("x=1.rel | y=1.rel | x.acq; y.acq | y.acq; x.acq", "1010", true),
        ("x=1.vol | y=1.vol | x.vol; y.vol | y.vol; x.vol", "1010", false),
        ("x=1 | y=1 | x; full; y | y; full; x", "1010", false),
        // One place: nobody goes back, and all agree.
        ("x=1 | x; x", "10", false),
        ("x=1; x=2 | x; x", "21", false),
        ("x=1 | x=2 | x; x | x; x", "1221", false),
        // Each loads, and then stores for the other.
        ("x.acq; y=1.rel | y.acq; x=1.rel", "11", false),
    ];
    for (program, given, is_allowed) in programs {
        assert_eq!(seen(Memory::jam(), program).contains(given), is_allowed, "{program}: {given}");
    }
}

/// Where `jam` isn't as the paper has it: `docs/reference/emulated/memory.md` tells of these.
#[test]
fn what_differs_from_the_rules_of_javas_access_modes() {
    // The rules allow it: plain loads can be put off.
    assert!(!seen(Memory::jam(), "x; y=1 | y; x=1").contains("11"));
    // They don't, and HotSpot on ARM does it: a plain load goes before a volatile store.
    assert!(seen(Memory::jam(), "x=1.vol; y | y=1.vol; x").contains("00"));
    // Nor do they allow this, which ARMv8.0 does: a plain store is seen before that of the compare-and-swap that it follows.
    assert!(seen(Memory::jam(), "x+1.vol; y=1 | y.acq; x").contains("010"));
}

/// A String's bytes: who has the String has its array, and so what is in that.
#[test]
fn what_was_there_before_a_constructors_end_is_seen_through_two_references() {
    let (published, object, array) = (X, Z, Z + 0x100);
    for name in ["views", "jam", "arm", "riscv", "power", "armv7"] {
        let (mut m, none) = (Memory::named(name).unwrap(), Known::default());
        (1..3).for_each(|t| m.begin(0, t));
        m.write(1, array, 4, 7, Plain, none, none, 0);
        m.write(1, object, 4, reference_to(array), Plain, none, none, 0);
        if m.freezes_fields() {
            m.freeze(1, object as i64, vec![(object, 4)]);
        } else {
            m.fence_of(1, Fences::Stores(crate::hotspot::Stays::Final), 0);
        }
        m.write(1, published, 4, reference_to(object), Plain, none, none, 0);
        let (o, known) = m.read(2, published, 4, Plain, 0, true, none, 0);
        let o = reference_of(o);
        assert_eq!(o, object as i64);
        assert_eq!(m.ways_to_load(2, object, 4, Plain, o, known), 1, "{name}");
        let (a, known) = m.read(2, object, 4, Plain, o, true, known, 0);
        let a = reference_of(a);
        for way in 0..m.ways_to_load(2, a as u64, 4, Plain, a, known) {
            assert_eq!(m.clone().read(2, a as u64, 4, Plain, a, false, known, way).0, 7, "{name}, {way}");
        }
    }
}

/// A thread makes an object of two fields, 7 in each, and leaves it at X for another, that loads the reference plainly. In how many
/// ways does that one load each field? The constructor can end early, late, or be another object's.
#[test]
fn by_javas_rules_the_end_of_a_constructor_is_for_the_final_fields_of_its_object() {
    let (none, object, other) = (Known::default(), Z, Z + 0x100);
    let (is_final, is_not) = (object, object + 4);
    let store = |m: &mut Memory, t, at, v| m.write(t, at, 4, v, Plain, none, none, 0);
    let refer = |m: &mut Memory, t, at| {
        let v = m.read(t, at, 4, Plain, 0, true, none, 0).0;
        assert_eq!(reference_of(v), object as i64);
    };
    let ways = |m: &Memory, t, at| m.ways_to_load(t, at, 4, Plain, object as i64, none);
    let both = |m: &Memory, t| (ways(m, t, is_final), ways(m, t, is_not));
    let made = || {
        let mut m = Memory::jam();
        (1..5).for_each(|t| m.begin(0, t));
        store(&mut m, 1, is_final, 7);
        store(&mut m, 1, is_not, 7);
        m
    };
    let freeze = |m: &mut Memory| m.freeze(1, object as i64, vec![(is_final, 4)]);
    // Its own: the field that isn't final can still be 0.
    let mut m = made();
    freeze(&mut m);
    store(&mut m, 1, X, reference_to(object));
    refer(&mut m, 2, X);
    assert_eq!(both(&m, 2), (1, 2));
    // Who got it hands it on, plainly too.
    store(&mut m, 2, Y, reference_to(object));
    refer(&mut m, 3, Y);
    assert_eq!(both(&m, 3), (1, 2));
    // Another object's that ends before the reference is stored.
    let mut m = made();
    store(&mut m, 1, other, 1);
    m.freeze(1, other as i64, vec![(other, 4)]);
    store(&mut m, 1, X, reference_to(object));
    refer(&mut m, 2, X);
    assert_eq!(both(&m, 2), (2, 2));
    // The reference gets out before the end: who takes that one, and who takes it from there, has nothing of the later end.
    let mut m = made();
    store(&mut m, 1, X, reference_to(object));
    freeze(&mut m);
    refer(&mut m, 2, X);
    store(&mut m, 2, Y, reference_to(object));
    refer(&mut m, 3, Y);
    assert_eq!((both(&m, 2), both(&m, 3)), ((2, 2), (2, 2)));
    // But who stores it again after that hands on the end, too.
    store(&mut m, 1, X, reference_to(object));
    refer(&mut m, 4, X);
    assert_eq!(both(&m, 4), (1, 2));
    // What is stored to a final field after the end isn't what was frozen.
    let mut m = made();
    freeze(&mut m);
    store(&mut m, 1, is_final, 8);
    freeze(&mut m);
    store(&mut m, 1, X, reference_to(object));
    refer(&mut m, 2, X);
    let seen: Vec<_> = (0..2).map(|w| m.clone().read(2, is_final, 4, Plain, object as i64, false, none, w).0).collect();
    assert_eq!((both(&m, 2).0, seen), (2, vec![8, 7]));
    // An array of references that is copied by eight bytes at a time: each of the two has its own.
    let mut m = made();
    freeze(&mut m);
    m.write(1, X, 8, reference_to(object) << 32 | reference_to(other), Plain, none, none, 0);
    let (two, copy) = (m.read(2, X, 8, Plain, 0, false, none, 0).0, Z + 0x300);
    m.write(2, copy, 8, two, Plain, none, none, 0);
    refer(&mut m, 3, copy + 4);
    assert_eq!((both(&m, 2), both(&m, 3)), ((1, 2), (1, 2)));
}

/// What a final field leads to is as it was at the constructor's end, also where the way goes through what nobody stored to lately,
/// and what a field leads to that isn't final is not.
#[test]
fn by_javas_rules_what_a_final_field_leads_to_is_as_it_was_at_the_constructors_end() {
    let (none, object, array, inner) = (Known::default(), Z, Z + 0x100, Z + 0x200);
    for (by_final, older) in [(true, 1), (false, 2)] {
        let mut m = Memory::jam();
        m.fill(array, &(reference_to(inner) as u32).to_le_bytes());
        (1..3).for_each(|t| m.begin(0, t));
        m.write(1, inner, 4, 7, Plain, none, none, 0);
        m.write(1, object, 4, reference_to(array), Plain, none, none, 0);
        m.freeze(1, object as i64, vec![(if by_final { object } else { object + 4 }, 4)]);
        m.write(1, X, 4, reference_to(object), Plain, none, none, 0);
        let mut at = 0;
        for next in [X, object, array] {
            at = reference_of(m.read(2, next, 4, Plain, at, true, none, 0).0);
        }
        assert_eq!((at, m.ways_to_load(2, inner, 4, Plain, at, none)), (inner as i64, older), "{by_final}");
    }
}

/// Or the last value of all would be another for one than for the others.
#[test]
fn a_store_on_its_way_on_power_doesnt_come_after_what_the_kernel_put_there() {
    let (mut m, none) = (Memory::named("power").unwrap(), Known::default());
    (1..3).for_each(|t| m.begin(0, t));
    m.write(1, X, 4, 1, Plain, none, none, 1);
    m.kernel_stores(None, X, &7i32.to_le_bytes());
    while let Some((n, t)) = m.power().unwrap().can_reach().first().copied() {
        assert!(m.reach(n, t));
    }
    assert_eq!([0, 1, 2].map(|t| m.latest_value(t, X, 4)), [7; 3]);
}

/// The other's store is out and hasn't come here: the thread can't see that it fails, nor store.
#[test]
fn a_compare_and_swap_on_power_that_can_only_send_its_barrier_isnt_done_by_that() {
    let mut m = Memory::named("power").unwrap();
    (1..3).for_each(|t| m.begin(0, t));
    let none = Known::default();
    let of = |new| Swap { address: none, known: none, ..Swap::whole(X, 4, 0, new) };
    let alone = m.ways_to_swap(1, &of(1));
    assert_eq!((alone, m.swap_so(1, &of(1), 1).result), (2, 0));
    assert_eq!((m.latest_value(1, X, 4), m.latest_value(2, X, 4), m.ways_to_swap(2, &of(2))), (1, 0, 1));
    assert!(m.is_only_a_barrier(2, &Instruction::Swap(of(2)), 0));
    let n = m.power().unwrap().can_reach().iter().find(|r| r.1 == 2).unwrap().0;
    assert!(m.reach(n, 2));
    assert_eq!(m.swap_so(2, &of(2), 0).result, 1);
}

#[test]
fn a_constructors_barrier_on_32_bit_arm_is_there_but_with_the_quirk() {
    for (bare, count) in [(true, 0), (false, 1)] {
        let mut m = Memory::named("armv7-interpreted").unwrap();
        m.for_jdk(25);
        m.set_bare_final_fields(bare);
        let (Backend::Arm { code, .. } | Backend::Power { code, .. }) = &m.backend else { panic!("not ARM") };
        assert_eq!(code.all.store_fence(Stays::Final).len(), count);
    }
}

/// It stood before a volatile store whose barrier had gone out, and did it in order. The next one has a barrier too.
#[test]
fn a_barrier_of_power_that_went_out_before_a_time_in_order_is_none_of_a_later_store() {
    let mut m = Memory::named("power").unwrap();
    (1..3).for_each(|t| m.begin(0, t));
    let none = Known::default();
    // Another store is on its way, so the barrier can go out by itself: the last way there is.
    let sends_barrier = |m: &mut Memory, v| {
        m.write(1, Y, 4, v, Plain, none, none, 1);
        let way = m.ways_to_store(1, X, 4, Volatile, none, none) - 1;
        m.write(1, X, 4, v, Volatile, none, none, way);
        m.power().unwrap().is_ahead(1, X)
    };
    assert!(sends_barrier(&mut m, 1) && m.at(X, 4) == 0);
    m.settle();
    m.in_order(true);
    m.write(1, X, 4, 1, Volatile, none, none, 0);
    assert_eq!((m.at(X, 4), m.ways_to_load(2, X, 4, Plain, 0, none)), (1, 1));
    m.in_order(false);
    assert!(!m.power().unwrap().is_ahead(1, X), "that one is for the store that was done meanwhile");
    assert!(sends_barrier(&mut m, 2) && m.at(X, 4) == 1);
}

#[test]
fn a_light_barrier_on_power_brings_nothing_to_others_by_itself() {
    for (kind, there) in [(Fences::Stores(Stays::Final), 0), (Fences::Loads, 0), (Fences::Full, 1)] {
        let mut m = Memory::named("power").unwrap();
        (1..3).for_each(|t| m.begin(0, t));
        m.write(1, X, 4, 1, Plain, Known::default(), Known::default(), 1);
        m.fence_of(1, kind, 0);
        assert_eq!(m.latest_value(2, X, 4), there, "{kind:?}");
    }
}

/// The thread stays before its volatile load until all have what the sync before that holds back.
#[test]
fn a_sync_can_go_out_and_take_its_time_before_a_volatile_load_on_power() {
    let mut m = Memory::named("power").unwrap();
    (1..3).for_each(|t| m.begin(0, t));
    let none = Known::default();
    // Its own thread alone has it.
    assert_eq!(m.ways_to_store(1, X, 4, Plain, none, none), 2);
    m.write(1, X, 4, 1, Plain, none, none, 1);
    assert_eq!((m.latest_value(1, X, 4), m.latest_value(2, X, 4), m.at(X, 4)), (1, 0, 0));
    let load = Instruction::Load { at: Y, size: 4, order: Volatile, address: none };
    let ways = m.ways_to_load(1, Y, 4, Volatile, 0, none);
    assert!(m.is_only_a_barrier(1, &load, ways - 1) && !m.is_only_a_barrier(1, &load, 0));
    m.sends_barrier(1, &load, ways - 1);
    assert_eq!(m.ways_to_load(1, Y, 4, Volatile, 0, none), 0);
    while let Some((n, t)) = m.power().unwrap().can_reach().first().copied() {
        assert_eq!(m.ways_to_load(1, Y, 4, Volatile, 0, none), 0);
        assert!(m.reach(n, t));
    }
    // It has gone out: there isn't another.
    assert_eq!(m.ways_to_load(1, Y, 4, Volatile, 0, none), 1);
    assert_eq!((m.at(X, 4), m.latest_value(2, X, 4)), (1, 1));
}

/// Which of a monitor's comings and goings are full barriers in HotSpot's port for 32-bit ARM.
#[test]
fn on_32_bit_arm_only_jdk_25_has_a_barrier_at_entering_a_monitor_again() {
    let there = |jdk, does: &dyn Fn(&mut Memory)| {
        let mut m = Memory::named("armv7").unwrap();
        m.for_jdk(jdk);
        (1..3).for_each(|t| m.begin(0, t));
        m.enter(1, 100);
        // Its own thread alone has it.
        m.write(1, X, 4, 1, Plain, Known::default(), Known::default(), 1);
        does(&mut m);
        m.latest_value(2, X, 4)
    };
    for jdk in [21, 25] {
        assert_eq!(there(jdk, &|m| m.enter(1, 200)), 1);
        assert_eq!(there(jdk, &|m| m.leave(1, 100, 0, false)), 1);
        assert_eq!(there(jdk, &|m| m.enters_again(1)), (jdk == 25) as i64);
    }
}

fn openj9s(runs: Runs, cpu: Cpu) -> Code {
    Code { runs, jdk: 21, cpu, maker: Maker::OpenJ9, ..Code::default() }
}

/// Once the JVM is OpenJ9 the memory asks OpenJ9's table, and HotSpot's again when it is that again.
#[test]
fn a_memory_whose_jvm_is_openj9_has_openj9s_volatile_store() {
    let mut m = Memory::named("arm").unwrap();
    (1..3).for_each(|t| m.begin(0, t));
    // A plain load that was left open keeps HotSpot's store back, which releases, and not OpenJ9's.
    m.leave_open(1, Y, 4, Known::default());
    let ways = |m: &Memory| m.ways_to_store(1, X, 4, Volatile, Known::default(), Known::default());
    assert_eq!(ways(&m), 0);
    assert!(m.has_instructions_of(Maker::OpenJ9));
    m.set_maker(Maker::OpenJ9);
    assert_eq!(ways(&m), 1);
    m.set_maker(Maker::HotSpot);
    assert_eq!(ways(&m), 0);
    assert!(Memory::named("power").unwrap().has_instructions_of(Maker::OpenJ9));
    assert!(!Memory::named("armv7").unwrap().has_instructions_of(Maker::OpenJ9));
}

/// What differs between OpenJ9's compiled code and its interpreter on ARM: a store that releases, and the fences of
/// stores.
#[test]
fn on_arm_openj9s_interpreter_has_a_release_store_as_a_volatile_one_and_weaker_fences_of_stores() {
    use crate::hotspot::Made;
    use Barrier::{Full, Stores};
    let (compiled, interpreter) = (openj9s(Runs::Compiled, Cpu::Atomics), openj9s(Runs::Interpreter, Cpu::Atomics));
    for code in [compiled, interpreter] {
        assert_eq!(code.load(Plain), Made { before: &[], how: Loads::Plain, after: None });
        for order in [Volatile, AcquireRelease] {
            assert_eq!(code.load(order), Made { before: &[], how: Loads::Plain, after: Some(Barrier::Loads) });
        }
        assert_eq!(code.store(Volatile), Made { before: &[Stores], how: false, after: Some(Full) });
        assert_eq!(code.store_fence(Stays::Final), &[Stores]);
        assert_eq!(code.load_fence(), Barrier::Loads);
        assert!(code.enter().is_barrier());
    }
    assert_eq!(compiled.store(AcquireRelease), Made { before: &[Stores], how: false, after: None });
    assert_eq!(interpreter.store(AcquireRelease), interpreter.store(Volatile));
    for stays in [Stays::All, Stays::Stores] {
        assert_eq!((compiled.store_fence(stays), interpreter.store_fence(stays)), (&[Full][..], &[Stores][..]));
    }
    // With atomic instructions a compare-and-swap is a barrier by itself, whatever its mode.
    for order in [Swaps::Volatile, Swaps::Plain, Swaps::Unused] {
        let made = compiled.swap(order, true);
        assert!(made.how.is_barrier() && made.before.is_empty() && made.after.is_none(), "{order:?}");
        assert_eq!(interpreter.swap(order, true), Made { before: &[Stores], how: made.how, after: Some(Full) });
    }
}

/// OpenJ9's interpreter leaves a monitor by a plain store, which a load that is still open doesn't hold back; its
/// compiled code by one that releases, which waits for all before it.
#[test]
fn on_arm_openj9s_interpreter_lets_a_monitor_go_while_a_load_is_open_and_its_compiled_code_doesnt() {
    for (memory, ways) in [("arm-interpreted", 1), ("arm", 0)] {
        let mut m = Memory::named(memory).unwrap();
        m.set_maker(Maker::OpenJ9);
        (1..3).for_each(|t| m.begin(0, t));
        m.enter(1, 100);
        m.leave_open(1, Y, 4, Known::default());
        assert!(m.can_put_off_leaving(1, false, false), "{memory}");
        // One that a thread waits on is left by a compare-and-swap, which isn't put off.
        assert!(!m.can_put_off_leaving(1, true, false), "{memory}");
        m.put_off_leaving(1, 100, false);
        assert!(m.has_deferred_unlock(100), "{memory}");
        assert_eq!(m.late(1, 1), ways, "{memory}");
    }
}

/// The interpreter and C2 have an `isync` behind a volatile load, which stands for the later loads. C1 has an `lwsync`.
#[test]
fn on_power_c1_has_an_lwsync_behind_a_volatile_load() {
    use crate::hotspot::OnPower;
    let of = |runs| Code { runs, jdk: 21, ..Code::default() }.load_on_power(Volatile);
    let (full, light) = (Some(Barrier::Full), Some(Barrier::Light));
    assert_eq!(of(Runs::Quick), OnPower { before: full, stands: false, after: light });
    for runs in [Runs::Interpreter, Runs::Compiled] {
        assert_eq!(of(runs), OnPower { before: full, stands: true, after: None });
    }
}

/// What OpenJ9 has for POWER: nothing that orders behind a load, a `sync` behind a volatile store, a fence of loads
/// that is nothing.
#[test]
fn on_power_openj9s_loads_are_all_plain_and_its_volatile_store_has_a_sync_behind_it() {
    use crate::hotspot::OnPower;
    let (compiled, interpreter) = (openj9s(Runs::Compiled, Cpu::Atomics), openj9s(Runs::Interpreter, Cpu::Atomics));
    let light = Some(Barrier::Light);
    for code in [compiled, interpreter] {
        for order in [Plain, AcquireRelease, Volatile] {
            assert_eq!(code.load_on_power(order), OnPower::default());
        }
        assert_eq!(code.store_on_power(Plain), OnPower::default());
        assert_eq!(code.store_on_power(Volatile), OnPower { before: light, stands: false, after: Some(Barrier::Full) });
        assert_eq!(code.fence_on_power(None), None);
        for stays in [Stays::All, Stays::Stores, Stays::Final] {
            assert_eq!(code.fence_on_power(Some(stays)), light);
        }
        assert_eq!(
            code.swap_on_power(Swaps::Plain),
            OnPower { before: light, stands: false, after: Some(Barrier::Full) }
        );
        assert!(!code.has_weak_swaps_on_power() && !code.enters_behind_a_barrier_on_power());
    }
    assert_eq!(compiled.store_on_power(AcquireRelease), OnPower { before: light, stands: false, after: None });
    for stays in [Stays::Return, Stays::Made] {
        assert_eq!((compiled.fence_on_power(Some(stays)), interpreter.fence_on_power(Some(stays))), (None, light));
        assert_eq!((compiled.store_fence(stays), interpreter.store_fence(stays)), (&[][..], &[Barrier::Stores][..]));
    }
    assert_eq!(interpreter.store_on_power(AcquireRelease), interpreter.store_on_power(Volatile));
    assert!(compiled.leaves_a_failed_swap_bare() && !interpreter.leaves_a_failed_swap_bare());
}

/// Assumed of OpenJ9's interpreter on POWER, and not read: a `sync` before it takes a monitor. Its compiled code has
/// nothing before that.
#[test]
fn on_power_openj9s_interpreter_enters_a_monitor_behind_a_sync_and_its_compiled_code_behind_nothing() {
    for (memory, there) in [("power-interpreted", 1), ("power", 0)] {
        let mut m = Memory::named(memory).unwrap();
        m.set_maker(Maker::OpenJ9);
        (1..3).for_each(|t| m.begin(0, t));
        // Its own thread alone has it.
        m.write(1, X, 4, 1, Plain, Known::default(), Known::default(), 1);
        assert!(m.can_enter(1, 100, false));
        m.enter(1, 100);
        assert_eq!(m.latest_value(2, X, 4), there, "{memory}");
    }
}

/// OpenJ9 leaves one that a thread waits on in the JVM's own code, by a compare-and-swap that is a full barrier, from
/// its interpreter as from compiled code: the thread's own store has come to memory before any later load.
#[test]
fn openj9_leaves_an_inflated_monitor_with_a_full_barrier() {
    for name in ["arm", "arm-interpreted", "arm-8.0", "power", "power-interpreted"] {
        for inflated in [false, true] {
            let mut m = Memory::named(name).unwrap();
            m.set_maker(Maker::OpenJ9);
            (1..3).for_each(|t| m.begin(0, t));
            m.enter(1, 100);
            // On POWER only its own thread has it at first.
            m.write(1, X, 4, 1, Plain, Known::default(), Known::default(), name.starts_with("power") as usize);
            m.write(2, Y, 4, 1, Plain, Known::default(), Known::default(), 0);
            // On POWER the way that brings nothing more to the others.
            m.leave(1, 100, name.starts_with("power") as usize, inflated);
            if name.starts_with("power") {
                assert_eq!(m.latest_value(2, X, 4), inflated as i64, "{name} {inflated}");
            } else {
                assert_eq!(m.ways_to_load(1, Y, 4, Plain, 0, Known::default()) == 1, inflated, "{name} {inflated}");
            }
        }
    }
}

/// HotSpot leaves a monitor that a thread waits on in the JVM's own code, with a full barrier behind the store that lets
/// it go; C2's code of JDK 25 has one too, and C2's of JDK 21 none. Behind it no load takes what was there before.
#[test]
fn on_arm_a_full_barrier_stands_behind_leaving_an_inflated_monitor_but_in_c2s_code_of_jdk_21() {
    let ways = |name: &str, jdk, inflated| {
        let mut m = Memory::named(name).unwrap();
        m.for_jdk(jdk);
        (1..3).for_each(|t| m.begin(0, t));
        m.enter(1, 100);
        m.write(2, Y, 4, 1, Plain, Known::default(), Known::default(), 0);
        m.leave(1, 100, 0, inflated);
        m.ways_to_load(1, Y, 4, Plain, 0, Known::default())
    };
    for (name, jdk, fenced) in [("arm", 21, false), ("arm", 25, true), ("arm-interpreted", 25, true)] {
        let (thin, inflated) = (ways(name, jdk, false), ways(name, jdk, true));
        assert!(thin > 1, "{name} {jdk}");
        assert_eq!(inflated == 1, fenced, "{name} {jdk}");
    }
}

/// Two threads store to one place in turn and load it, while a third stands still, for which every old value has to stay.
/// What a load costs doesn't grow with those.
#[test]
fn a_load_costs_no_more_after_many_stores_to_its_place() {
    for name in ["arm", "power"] {
        let mut m = Memory::named(name).unwrap();
        (1..4).for_each(|t| m.begin(0, t));
        let mut round = |n: i64| {
            let began = std::time::Instant::now();
            for i in 0..n {
                let t = 1 + i as u32 % 2;
                assert!(m.ways_to_load(t, X, 4, Volatile, 0, Known::default()) > 0);
                m.write(t, X, 4, i, Volatile, Known::default(), Known::default(), 0);
            }
            began.elapsed()
        };
        round(1000);
        let first = round(3000);
        round(60_000);
        let last = round(3000);
        assert!(last < first * 6 + std::time::Duration::from_millis(50), "{name}: {first:?}, then {last:?}");
    }
}

/// Two processes with a file that both have mapped, of which one stores and the other loads in all the ways it can: what
/// it can load of the second place and then of the first. `calls`: a call of the kernel's is between the two loads.
fn across(name: &str, stored: Order, loaded: Order, calls: bool) -> BTreeSet<(i64, i64)> {
    let none = Known::default();
    let mut both = [Memory::named(name).unwrap(), Memory::named(name).unwrap()];
    let file = determino_base::places::Place::Node(1);
    let at = both.each_mut().map(|m| m.space.map(file.clone(), &[0; 64], None, false, (0, 64)).unwrap());
    both.iter_mut().for_each(|m| m.shares_files());
    let [mut one, mut other] = both;
    for (place, order) in [(0, Plain), (32, stored)] {
        one.write(0, at[0] + place, 4, 1, order, none, none, 0);
        one.drain(0);
        for (_, from, bytes) in one.space.take_touched() {
            other.other_process_stores(at[1] + from, &bytes);
        }
    }
    let mut out = BTreeSet::new();
    for way in 0..other.ways_to_load(0, at[1] + 32, 4, loaded, 0, none) {
        let mut m = other.clone();
        let (second, _) = m.read(0, at[1] + 32, 4, loaded, 0, false, none, way);
        if calls {
            m.calls_kernel(0);
        }
        for way in 0..m.ways_to_load(0, at[1], 4, Plain, 0, none) {
            out.insert((second, m.clone().read(0, at[1], 4, Plain, 0, false, none, way).0));
        }
    }
    out
}

/// Two single threads: each of them is alone in its process, and its loads still pass each other.
#[test]
fn a_thread_can_load_another_processs_stores_out_of_order_unless_its_own_barriers_or_a_call_forbid_it() {
    let has = |all: &[(i64, i64)]| all.iter().copied().collect::<BTreeSet<_>>();
    for name in ["arm", "riscv", "power", "armv7", "views"] {
        assert_eq!(across(name, Volatile, Plain, false), has(&[(0, 0), (0, 1), (1, 0), (1, 1)]), "{name}");
        assert!(!across(name, Volatile, Volatile, false).contains(&(1, 0)), "{name}");
        assert_eq!(across(name, Volatile, Plain, true).iter().map(|o| o.1).collect::<Vec<_>>(), [1, 1], "{name}");
    }
    for name in ["plain", "x86"] {
        assert_eq!(across(name, Plain, Plain, false), has(&[(1, 1)]), "{name}");
    }
}

/// On ARM and POWER both halves of an atomic instruction are done before another process stores there.
#[test]
fn an_atomic_instruction_on_what_another_process_stores_to_is_one_step() {
    for name in ["arm", "power", "armv7"] {
        let mut m = Memory::named(name).unwrap();
        (1..3).for_each(|t| m.begin(0, t));
        let x = m.space.map(determino_base::places::Place::Node(1), &[0; 8], None, false, (0, 8)).unwrap();
        m.shares_files();
        let swap = Swap::whole(x, 4, 0, 1);
        for way in 0..m.ways_to_swap(1, &swap) {
            let mut m = m.clone();
            if m.is_only_a_barrier(1, &Instruction::Swap(swap), way) {
                continue;
            }
            assert_eq!(m.swap_so(1, &swap, way).result, 0, "{name}");
            assert_eq!(m.space.take_touched().last().map(|t| t.2[0]), Some(1), "{name}, {way}: it isn't in the file");
        }
    }
}

/// Since JDK 28 C1 on 64-bit ARM keeps volatile accesses in order by the loads and stores themselves, as C2 does. Before
/// that it has the interpreter's barriers, and with other processors it still has.
#[test]
fn c1_of_jdk_28_on_arm_has_loads_that_acquire_and_stores_that_release() {
    let code = |jdk, cpu, runs| Code { jdk, cpu, ..Code::default() }.when(runs);
    let on_arm = |jdk, runs| code(jdk, Cpu::Atomics, runs);
    let (quick, compiled) = (on_arm(28, Runs::Quick), on_arm(28, Runs::Compiled));
    for order in [Plain, AcquireRelease, Volatile] {
        assert_eq!(quick.load(order), compiled.load(order));
        assert_eq!(on_arm(25, Runs::Quick).load(order), on_arm(25, Runs::Interpreter).load(order));
        assert_eq!(on_arm(25, Runs::Quick).store(order), on_arm(25, Runs::Interpreter).store(order));
        let narrow = |runs| code(28, Cpu::Narrow, runs);
        assert_eq!(narrow(Runs::Quick).store(order), narrow(Runs::Interpreter).store(order));
    }
    // It has no weaker one for `setRelease`.
    assert_eq!(quick.store(AcquireRelease), compiled.store(Volatile));
    assert_eq!(quick.swap(Swaps::Release, false), compiled.swap(Swaps::Volatile, false));
    // The interpreter's volatile load has its barrier before it, and needs it.
    assert_eq!(on_arm(28, Runs::Interpreter).load(Volatile).before, [Barrier::Full]);
}

/// Since JDK 28 a compare-and-swap on RISC-V that finds another value is a load that acquires and nothing more.
#[test]
fn on_riscv_a_swap_of_jdk_28_that_stored_nothing_has_no_fence_behind_it() {
    let code = |jdk, runs| Code { jdk, cpu: Cpu::RiscV, ..Code::default() }.when(runs);
    for runs in [Runs::Quick, Runs::Compiled] {
        assert!(code(28, runs).leaves_a_failed_swap_bare() && !code(25, runs).leaves_a_failed_swap_bare());
        assert_eq!(code(28, runs).swap(Swaps::Volatile, false).before, []);
    }
    assert!(!code(28, Runs::Interpreter).leaves_a_failed_swap_bare());
}

/// Who looks on can't tell from the numbers before and after: a weak one may leave the same number there without storing.
#[test]
fn a_compare_and_swap_tells_what_it_found_and_whether_it_stored() {
    let mut fail_for_no_reason = vec![];
    for name in ["plain", "x86", "views", "jam", "arm", "armv7", "riscv", "power", "s390x"] {
        let mut m = Memory::named(name).unwrap();
        (1..3).for_each(|t| m.begin(0, t));
        m.fill(X, &7i32.to_le_bytes());
        let was = m.at(X, 4);
        for (old, new, weak, tells) in [(was, was, true, false), (was, 9, false, true), (8, 9, false, false)] {
            let s = Swap { weak, tells, ..Swap::whole(X, 4, old, new) };
            let mut stored = vec![];
            for way in 0..m.ways_to_swap(1, &s) {
                let mut m = m.clone();
                if m.is_only_a_barrier(1, &Instruction::Swap(s), way) {
                    continue;
                }
                let did = m.swap_so(1, &s, way);
                assert_eq!((did.loaded, m.latest_value(1, X, 4)), (was, if did.stored { new } else { was }), "{name}");
                assert_eq!(did.result, if tells { was } else { did.stored as i64 }, "{name}");
                stored.push(did.stored);
            }
            assert_eq!(stored.contains(&true), old == was, "{name}: {stored:?}");
            // And a strong one doesn't fail for no reason.
            assert!(weak || stored.iter().all(|s| *s == (old == was)), "{name}: {stored:?}");
            fail_for_no_reason.extend((old == was && stored.contains(&false)).then_some(name));
        }
    }
    assert_eq!(fail_for_no_reason, ["jam", "riscv", "power"]);
}

fn androids(runs: Runs, cpu: Cpu) -> Code {
    Code { runs, jdk: 17, cpu, maker: Maker::Art, ..Code::default() }
}

/// Android's runtime on ARM: loads that acquire and stores that release, and no barrier next to either.
#[test]
fn on_arm_androids_accesses_order_by_themselves_and_only_its_compiled_code_has_weaker_swaps() {
    use crate::hotspot::Made;
    use Barrier::{Full, Stores};
    for cpu in [Cpu::Atomics, Cpu::Pairs] {
        let (compiled, interpreter) = (androids(Runs::Compiled, cpu), androids(Runs::Interpreter, cpu));
        for code in [compiled, interpreter] {
            assert_eq!(code.load(Plain), Made { before: &[], how: Loads::Plain, after: None });
            assert_eq!(code.store(Plain), Made { before: &[], how: false, after: None });
            for order in [Volatile, AcquireRelease] {
                assert_eq!(code.load(order), Made { before: &[], how: Loads::Acquires, after: None });
                assert_eq!(code.store(order), Made { before: &[], how: true, after: None });
            }
            for stays in [Stays::Made, Stays::Final] {
                assert_eq!(code.store_fence(stays), &[Stores]);
            }
            assert_eq!(code.store_fence(Stays::All), &[Full]);
            let (enter, leave, both) = (code.enter(), code.leave(), code.swap(Swaps::Volatile, false));
            assert!(enter.acquires && !enter.releases && leave.releases && !leave.acquires);
            assert!(both.how.acquires && both.how.releases && both.before.is_empty() && both.after.is_none());
            assert!(!code.has_barriers_at_monitors());
        }
        let swaps = |code: Code, order| (code.swap(order, false).how.acquires, code.swap(order, false).how.releases);
        for (order, how) in
            [(Swaps::Acquire, (true, false)), (Swaps::Release, (false, true)), (Swaps::Plain, (false, false))]
        {
            assert_eq!((swaps(compiled, order), swaps(interpreter, order)), (how, (true, true)));
        }
        assert_eq!(
            (compiled.store_fence(Stays::Return), interpreter.store_fence(Stays::Return)),
            (&[][..], &[Stores][..])
        );
        assert_eq!(
            (compiled.store_fence(Stays::Stores), interpreter.store_fence(Stays::Stores)),
            (&[Stores][..], &[Full][..])
        );
    }
}

/// Nothing stands behind leaving a monitor, inflated or not: a later load can take what was there before.
#[test]
fn on_arm_androids_runtime_has_no_barrier_behind_leaving_a_monitor() {
    for name in ["arm", "arm-interpreted", "arm-8.0"] {
        for inflated in [false, true] {
            let mut m = Memory::named(name).unwrap();
            m.set_maker(Maker::Art);
            (1..3).for_each(|t| m.begin(0, t));
            m.enter(1, 100);
            m.write(2, Y, 4, 1, Plain, Known::default(), Known::default(), 0);
            m.leave(1, 100, 0, inflated);
            assert_eq!(m.ways_to_load(1, Y, 4, Plain, 0, Known::default()), 2, "{name} {inflated}");
        }
    }
    for name in ["power", "s390x", "riscv", "armv7"] {
        assert!(!Memory::named(name).unwrap().has_instructions_of(Maker::Art), "{name}");
    }
}

/// A field that is loaded beside one that is stored to all the time: each load finds its last store at once, however many went
/// to the other since. With a look at each of those this takes minutes.
#[test]
fn a_load_beside_a_field_with_many_stores_is_as_fast_as_any() {
    let begun = std::time::Instant::now();
    for (name, beside, size) in [("arm", X + 4, 4), ("arm", X + 4, 1), ("views", X + 4, 4), ("views", X + 4, 1)] {
        let mut m = Memory::named(name).unwrap();
        (1..3).for_each(|t| m.begin(0, t));
        let none = Known::default();
        m.write(2, beside, size, 7, Plain, none, none, 0);
        for n in 0..200_000 {
            // For the short one also another neighbour, in turn.
            m.write(1, if size == 1 && n % 2 == 0 { X + 6 } else { X }, 2, n & 0xff, Plain, none, none, 0);
            assert!(m.ways_to_load(1, beside, size, Plain, 0, none) > 0);
        }
        assert_eq!(m.latest_value(1, beside, size), 7);
    }
    assert!(begun.elapsed().as_secs() < 30, "{:?}", begun.elapsed());
}

/// What the views find by the numbers that each store has of those before it, and by what changed since a thread last agreed, is
/// what a look at every store and at every volatile byte finds.
#[test]
fn what_the_views_look_up_is_what_a_look_at_everything_finds() {
    let mut seed = 7u64;
    let mut next = |n: u64| {
        seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
        (seed >> 33) % n
    };
    for mut m in [Memory::views(), Memory::jam()] {
        (1..4).for_each(|t| m.begin(0, t));
        let (mut agreed, mut looked) = (View::new(), 0);
        for step in 0..6000 {
            let (t, size) = (next(4) as u32, 1 << next(4));
            let at = 8 * (1 + next(3) * 500) + next(8 / size as u64) * size as u64;
            let order = [Plain, AcquireRelease, Volatile][next(3) as usize];
            match next(6) {
                0..2 => m.store(t, at, size, step & 0x7f, order),
                2 => {
                    let (kernel, value) = (next(2) == 0, (step as u64).to_le_bytes());
                    m.stores_at_once((!kernel).then_some(t), at, &value[..size as usize], Space::put);
                }
                _ => {
                    let way = next(m.older(t, at, size, order, 0) as u64 + 1) as usize;
                    m.load(t, at, size, order, 0, false, way);
                    let Backend::Views(v) = &m.backend else { unreachable!() };
                    for (cell, mask) in v.volatile.iter().filter(|_| order == Volatile) {
                        let Some(seen) = v.threads.living(t).view.get(cell) else { continue };
                        let to = agreed.get_or_default(*cell);
                        (0..8).filter(|b| mask >> b & 1 != 0).for_each(|b| to[b] = to[b].max(seen[b]));
                    }
                }
            }
            let Backend::Views(v) = &m.backend else { unreachable!() };
            let said = |w: &View| w.iter().filter(|e| *e.1 != [0; 8]).map(|(at, n)| (*at, *n)).collect::<Vec<_>>();
            assert_eq!(said(&v.agreed), said(&agreed), "step {step}");
            let p = Part::of(at, size);
            let Some(h) = v.history.get(&p.cell) else { continue };
            let than = next(h.len() as u64) as u32;
            let plain = (than + 1..h.len() as u32).rev().filter(|n| h[*n as usize].mask & p.mask() != 0);
            assert!(later(h, p, than).eq(plain), "step {step}");
            let last = |b: usize| (1..=than).rev().find(|n| h[*n as usize].mask >> b & 1 != 0).unwrap_or(0);
            let all: [u32; 8] = std::array::from_fn(|b| if p.bytes().contains(&b) { last(b) } else { 0 });
            assert_eq!(v.sources(p, than), all, "step {step}");
            looked += 1;
        }
        assert!(looked > 5000, "{looked}");
    }
}

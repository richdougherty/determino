package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.List;
import nz.rd.determino.interp.Platform.Arch;
import nz.rd.determino.interp.Platform.Tier;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.cpu.Memory;
import nz.rd.determino.interp.cpu.PropagatingStorage;
import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.Test;

/**
 * POWER's own storage (cpu.PropagatingStorage, {@code -Dinterp.power=storage}): the quick checks. The first four drive
 * the storage alone, each choice written out; the last two run programs on it. The searches that say which outcome
 * sets it gives take minutes each and are not here: see cpu/AGENTS.md for those made by hand.
 */
class PowerStorageTest {
    /** A storage whose choices ("arrives": which write, the last number for none) are these, in turn. */
    private static PropagatingStorage storage(Integer... choices) {
        ArrayDeque<Integer> left = new ArrayDeque<>(List.of(choices));
        Chooser script = (kind, n) -> {
            int pick = left.remove();
            assertTrue(pick < n, kind + ": " + pick + " of " + n);
            return pick;
        };
        return new PropagatingStorage(script);
    }

    private static Loc place() {
        return new Loc.Cell().loc();
    }

    private static Object readWith(PropagatingStorage s, int thread, Loc loc) {
        s.arrives(thread, loc);
        return s.read(thread, loc);
    }

    /** Two readers see two writes in opposite orders, each reading in order: what one memory cannot show. */
    @Test
    void aWriteReachesEachThreadSeparately() {
        PropagatingStorage s = storage(0, 1, 0, 1);
        Loc x = place(), y = place();
        s.write(0, x, 1);
        s.write(1, y, 1);
        assertEquals(1, readWith(s, 2, x));
        assertEquals(0, readWith(s, 2, y));
        assertEquals(1, readWith(s, 3, y));
        assertEquals(0, readWith(s, 3, x));
    }

    /**
     * The same with an lwsync between each reader's two reads (IRIW+lwsyncs, allowed on POWER): an lwsync in a thread
     * that writes nothing brings nothing to anybody. Straight to the outcome, since 20,000 random runs of the
     * program (probe.IRIWAddrLwsync) did not come to it.
     */
    @Test
    void lwsyncsBetweenTheReadsDoNotStopIt() {
        PropagatingStorage s = storage(0, 1, 0, 1);
        Loc x = place(), y = place();
        s.write(0, x, 1);
        s.write(1, y, 1);
        assertEquals(1, readWith(s, 2, x));
        assertTrue(s.passed(s.barrier(2, Memory.Barrier.LWSYNC)));
        assertEquals(0, readWith(s, 2, y));
        assertEquals(1, readWith(s, 3, y));
        assertTrue(s.passed(s.barrier(3, Memory.Barrier.LWSYNC)));
        assertEquals(0, readWith(s, 3, x));
    }

    /** And with a sync between them (IRIW+syncs, forbidden): once the first reader's sync is passed, the other reader has x. */
    @Test
    void syncsBetweenTheReadsDoStopIt() {
        PropagatingStorage s = storage(0, 0);
        Loc x = place(), y = place();
        s.observes(2, 0); // both readers are there from the start, as started threads are
        s.observes(3, 0);
        s.write(0, x, 1);
        s.write(1, y, 1);
        assertEquals(1, readWith(s, 2, x));
        s.pass(s.barrier(2, Memory.Barrier.FULL));
        assertEquals(1, readWith(s, 3, y));
        s.pass(s.barrier(3, Memory.Barrier.FULL));
        assertEquals(1, s.read(3, x), "the first reader's sync brought x to every thread");
        assertEquals(1, s.read(2, y), "and the second reader's brought y");
    }

    /** A sync is passed only once it is in every thread's list, behind what its thread had seen. */
    @Test
    void aSyncBringsWhatItsThreadHadSeenToEveryThread() {
        PropagatingStorage s = storage();
        Loc x = place();
        assertEquals(0, s.read(1, x));
        s.write(0, x, 1);
        assertEquals(0, s.read(1, x));
        s.pass(s.barrier(0, Memory.Barrier.FULL));
        assertEquals(1, s.read(1, x));
    }

    /** An lwsync waits for nobody, and a later write of its thread reaches another only with what was seen before it. */
    @Test
    void anLwsyncTravelsWithTheNextWriteOfItsThread() {
        PropagatingStorage s = storage(0);
        Loc x = place(), y = place();
        s.write(0, x, 1);
        Object lwsync = s.barrier(0, Memory.Barrier.LWSYNC);
        assertTrue(s.passed(lwsync));
        s.write(0, y, 1);
        assertEquals(0, s.read(1, x));
        assertEquals(1, readWith(s, 1, y));
        assertEquals(1, s.read(1, x), "the write before the lwsync came with the one after it");
    }

    /**
     * A fault there was: a write of another thread that reached a thread behind a barrier there was put after that
     * barrier in the order that coherence must not close a circle with. Only a thread's own writes are (PO11). Here
     * that made "the second write to l is before the first" out of: the second, a barrier in thread 0, z reaching
     * thread 0, a barrier in thread 1, the first reaching thread 1. The atomic of thread 1 then could not be brought
     * the last write to l.
     */
    @Test
    void aWriteFromElsewhereBehindABarrierOrdersNothing() {
        PropagatingStorage s = storage(0, 1, 0);
        Loc l = place(), z = place();
        s.observes(1, 0); // thread 1 is there from the start, so the first write to l still has somewhere to go
        s.write(0, l, 1);
        s.write(0, l, 2);
        s.barrier(1, Memory.Barrier.LWSYNC);
        s.write(1, z, 1);
        assertEquals(1, readWith(s, 0, z)); // thread 0: its second write, thread 1's lwsync, z
        s.barrier(1, Memory.Barrier.LWSYNC);
        assertEquals(1, readWith(s, 1, l)); // thread 1: z, its second lwsync, thread 0's first write
        assertEquals(2, s.atomic(1, l, v -> (Integer) v + 5));
        assertEquals(7, s.read(1, l));
        assertEquals(2, s.read(0, l));
        assertEquals(7, readWith(s, 0, l));
    }

    private static final Platform POWER = Platform.hotspot(Arch.PPC64, Tier.C2);

    private static <T> T withStorage(java.util.function.Supplier<T> body) {
        System.setProperty("interp.power", "storage");
        try {
            return body.get();
        } finally {
            System.clearProperty("interp.power");
        }
    }

    /** Random runs of a program with four threads, whose starts, ends and joins are atomics and barriers: each ends. */
    @Test
    void randomRunsEnd() {
        withStorage(() -> {
            Referee referee = new Referee(POWER, PlainTest.SOURCE);
            for (long seed = 1; seed <= 400; seed++) {
                String outcome = referee.random("probe.IRIWAddr", seed).outcome();
                assertTrue(outcome.matches("[01],[01],[01],[01]"), "seed " + seed + ": " + outcome);
            }
            return null;
        });
    }
}

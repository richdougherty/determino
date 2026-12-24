package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.SpinWaits;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A loop that waits with a fence in it is a spin like any other. A fence's step says it touches anything, which was taken for
 * a change the loop made: its thread went round until the step limit, a million steps, in every run where it came first,
 * and the run was made again with the loop assumed to be a spin ("[assumed spin: ...]" in the outcome).
 */
@Tag("reproducer")
class SpinWaitsTest {
    @Test
    void aLoopWithAFenceInItIsSeenToWait() {
        for (String loop : new String[] {"fullFence", "acquireFence", "loadLoadFence", "releaseFence", "twoWait"}) {
            for (MemoryModel m : MemoryModel.values()) {
                waits(loop, m);
            }
        }
    }

    /** POWER's volatile read has a {@code sync} before it, a step of its own. */
    @Test
    void aLoopThatReadsAVolatileIsSeenToWaitWhereTheReadHasABarrier() {
        for (MemoryModel m : MemoryModel.values()) {
            waits("volatileRead", m);
        }
    }

    /**
     * Two threads wait for a lock, each trying a compare-and-set: one that fails changes nothing, so it doesn't let the
     * other go on. Was: each let the other go on, and the lock's holder, younger, never stepped again.
     */
    @Test
    void twoThreadsThatSpinOnALockLetItsHolderGoOn() {
        for (MemoryModel m : MemoryModel.values()) {
            waits("twoWaitForALock", m);
        }
    }

    /** A get-and-set that puts back the value it found changes nothing anyone waits for, though it is a write. */
    @Test
    void aTestAndSetThatFindsTheLockTakenIsSeenToWait() {
        for (MemoryModel m : MemoryModel.values()) {
            waits("twoTestAndSet", m);
            waits("twoTestAndSetByHandle", m);
        }
    }

    /** What a get-and-set that changes nothing passes on, of its thread's writes before it, still reaches a loop that waits for them. */
    @Test
    void aWaiterIsToldByAWriteOfTheSameValue() {
        for (MemoryModel m : MemoryModel.values()) {
            waits("toldByTheSameValue", m);
        }
    }

    /**
     * Taking a monitor and letting it go, with nothing changed in between, is no change that a loop makes, nor one that
     * another waits for. Was: every turn changed the lock, so neither loop was seen to wait (80,000 steps).
     */
    @Test
    void aLoopThatLooksAtAFlagUnderALockIsSeenToWait() {
        for (MemoryModel m : MemoryModel.values()) {
            waits("twoPollUnderALock", m);
            waits("twoPollUnderALockHeldTwice", m);
            waits("twoPollUnderAnInflatedLock", m); // Which x86 leaves with a buffered store.
        }
    }

    /** But one that changes something under the lock is working: here, it would wait for ever. */
    @Test
    void aLoopThatChangesSomethingUnderALockIsNotTakenToWait() {
        assertEquals(0, spins("countsUnderALock"));
        assertTrue(spins("twoPollUnderALock") > 0);
    }

    /** How often a thread was taken to wait in {@code loop}'s usual run. */
    private static long spins(String loop) {
        AtomicLong spins = new AtomicLong();
        SearchResult r = Scenario.of(SpinWaits.class, loop)
                .edition(Edition.E2026_12_MINIMAL)
                .setup()
                .configure(c -> c.listening(v -> {
                    if (v.what().equals("spin")) {
                        spins.incrementAndGet();
                    }
                }))
                .bound(0)
                .maxRuns(1)
                .run();
        assertEquals(Set.of("done"), r.outcomes().keySet());
        return spins.get();
    }

    private static void waits(String loop, MemoryModel m) {
        SearchResult r = Scenario.of(SpinWaits.class, loop)
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(m)
                .setup()
                .configure(c -> c.stepLimit(5_000)) // A run that spins to the limit fails soon.
                .bound(2)
                .maxRuns(200)
                .run();
        String what = loop + " under " + m;
        assertEquals(Set.of("done"), r.outcomes().keySet(), what);
        assertEquals(0, r.recovered(), what);
        assertTrue(r.mostSteps() < 200, what + " took " + r.mostSteps() + " steps");
    }
}

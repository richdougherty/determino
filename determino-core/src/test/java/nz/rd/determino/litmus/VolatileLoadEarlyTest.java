package nz.rd.determino.litmus;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.x86.VolatileLoadEarly;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.Scenario;
import nz.rd.determino.Edition;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * C2 may read a field declared volatile ahead of the plain loads before it in the program: nothing holds it after them. Seen in
 * HotSpot 21's code on x86-64 ({@code y = s.a; x = s.v}: v loaded first), and in its results. It goes no further up than the
 * thread's last barrier, and what comes after it stays after it.
 */
@Tag("reproducer")
class VolatileLoadEarlyTest {
    private static Set<Object> outcomes(String method) {
        return new TreeSet<>(Scenario.of(VolatileLoadEarly.class, method).edition(Edition.E2026_12_TYPICAL)
                .memoryModel(MemoryModel.X86_64).explore(4, Reduction.NEEDED_DEPARTURES).outcomes().keySet());
    }

    @Test
    void aVolatileReadMayGoAheadOfThePlainReadBeforeIt() {
        assertEquals(Set.of("0 0", "1 0", "10 0", "11 0"), outcomes("plainThenVolatile")); // 10: a new, v old.
    }

    /** What it breaks: C2 compiles the reader to both reads of the sequence, then the data. */
    @Test
    void aSequenceLockNeedsAFenceBeforeItsSecondCheck() {
        assertEquals(Set.of("retry", "torn", "whole"), outcomes("sequenceLock"));
        assertEquals(Set.of("retry", "whole"), outcomes("sequenceLockFenced"));
    }

    /** C2 has the field's own read there, once {@code get} is inlined. */
    @Test
    void anAtomicsGetMayGoAheadToo() {
        assertEquals(Set.of("retry", "torn", "whole"), outcomes("atomicSequence"));
        assertEquals(Set.of("0 0", "1 0", "10 0", "11 0"), outcomes("plainThenCounter"));
        assertEquals(Set.of("0 0", "1 0", "11 0"), outcomes("plainThenArray"));
        assertEquals(Set.of("0 1", "1 0", "1 1"), outcomes("atomicDekker"));
    }

    /** By C2's code, of 21: a VarHandle's read, and an updater's, stay where they are. */
    @Test
    void aVarHandlesReadKeepsItsPlace() {
        assertEquals(Set.of("0 0", "1 0", "11 0"), outcomes("plainThenGetVolatile"));
    }

    @Test
    void twoReadsOfOneVolatileKeepTheirOrder() {
        assertEquals(Set.of("0 0", "1 0", "10 0", "11 0", "101 0", "111 0"), outcomes("plainBetweenTwoReads")); // Not 100, 110.
    }

    @Test
    void itDoesNotPassABarrier() {
        assertEquals(Set.of("0 1", "1 0", "1 1"), outcomes("dekker")); // Not 0 0.
        assertEquals(Set.of("0 0", "11 0"), outcomes("locked"));
    }

    /**
     * C2 moves the read up, not the barrier that follows it: the plain reads before the one stay before those after the other.
     * It never compiles {@code s.b; s.v; s.a} with a ahead of b, as it does without the volatile read.
     */
    @Test
    void whatFollowsItStaysAfterThePlainReadsBeforeIt() {
        assertEquals(Set.of("0 0", "1 0", "10 0", "11 0", "101 0", "111 0"), outcomes("acrossAVolatile")); // Not 100, 110.
    }

    @Test
    void whatFollowsItStaysAfterIt() {
        assertEquals(Set.of("0 0", "1 0", "11 0"), outcomes("published")); // Not 10: v new, a old.
    }
}

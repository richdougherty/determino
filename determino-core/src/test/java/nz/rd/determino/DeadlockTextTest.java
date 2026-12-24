package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Test;

/** A deadlock's outcome names each lock and who holds it, not the machinery that the wait is made of. */
class DeadlockTextTest {
    private static String detail(String method) {
        return Scenario.of(examples.Deadlocks.class, method).run(Oracle.usual()).label().strip();
    }

    @Test
    void aLockIsNamedWithTheThreadThatHoldsIt() {
        assertEquals(
                "DEADLOCK(main waits to lock ReentrantLock#1, held by second; second waits to lock ReentrantLock#2, held by main)",
                detail("locks"));
    }

    @Test
    void soIsAMonitor() {
        assertEquals(
                "DEADLOCK(main waits to lock Object@t.0#1, held by second; second waits to lock Object@t#1, held by main)",
                detail("monitors"));
    }

    @Test
    void aReadersWaitNamesTheWriter() {
        assertEquals(
                "DEADLOCK(main waits to join thread reader; reader waits to lock ReentrantReadWriteLock#1, held by main)",
                detail("readLockUnderWriteLock"));
    }

    @Test
    void aSynchroniserThatNobodyHoldsIsNamedAlone() {
        assertEquals("DEADLOCK(main waits to be unparked, parked for CountDownLatch#1)", detail("latch"));
        assertEquals("DEADLOCK(main waits to be unparked, parked for ConditionObject#1)", detail("condition"));
        assertEquals("DEADLOCK(main waits to be unparked)", detail("park"));
    }

    /** Where LockSupport is the run's own copy too. */
    @Test
    void theOwnerIsNamedInEveryEdition() {
        for (Edition e : Edition.values()) {
            assertEquals(detail("locks"), Scenario.of(examples.Deadlocks.class, "locks").edition(e).run(Oracle.usual()).label().strip(), e.toString());
        }
    }
}

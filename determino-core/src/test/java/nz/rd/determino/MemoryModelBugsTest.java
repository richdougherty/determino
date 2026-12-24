package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.dcl.FinalFields;
import examples.dcl.LazyInit;
import examples.dcl.Memoize;
import examples.park.Latch;
import examples.park.ParkingMutex;
import examples.queues.MpscLinkedQueue;
import examples.queues.SpscRing;
import java.util.Set;
import java.util.function.UnaryOperator;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * Bugs of the memory model, under the JMM: every broken variant is made to fail and its schedule replays; no correct
 * variant fails, even under the strictest settings (incoherent plain reads, spurious wakeups). Lazy initialisation,
 * final fields (JLS 17.5, with the deep guarantee and escapes), memoisation, LockSupport, a VarHandle ring and an
 * Unsafe queue.
 */
class MemoryModelBugsTest {
    private static final UnaryOperator<Scenario> STRICT = s -> s.incoherentPlainReads().spuriousWakeups();
    private static final UnaryOperator<Scenario> DEFAULT = s -> s;

    private static Scenario scenario(UnaryOperator<Scenario> settings, Class<?> c, String method, String variant) {
        return settings.apply(Scenario.of(c, method, variant).memoryModel(MemoryModel.JMM));
    }

    private static void noFailureIn(UnaryOperator<Scenario> settings, String correct, Class<?> c, String method, String variant) {
        Scenario s = scenario(settings, c, method, variant);
        // LibRuns skips PRUNED runs (a promise load buffering made and no thread kept): no outcome of the program.
        assertEquals(Set.of(correct), LibRuns.outcomes(s, 40), variant);
    }

    private static String madeToFail(UnaryOperator<Scenario> settings, String correct, Class<?> c, String method, String variant, int seeds) {
        // Some fail by hanging: a run to the default limit (1,000,000 steps) took seconds, again in its replay.
        Scenario s = scenario(settings, c, method, variant).stepLimit(100_000);
        for (int seed = 0; seed < seeds; seed++) {
            Outcome o = s.run(Oracle.random(seed, 0.3));
            if (o.kind() == Outcome.Kind.PRUNED) {
                continue; // A discarded run, not a failure of the program (as in LibRuns).
            }
            if (!o.label().equals(correct)) {
                assertEquals(o.label(), s.run(Oracle.replay(o.schedule(), false)).label(), variant + ": its schedule replays");
                return o.kind() == Outcome.Kind.FINISHED ? o.label() : o.kind().toString();
            }
        }
        assertNotNull(null, variant + " was never made to fail");
        return null;
    }

    private static String madeToFail(UnaryOperator<Scenario> settings, String correct, Class<?> c, String method, String variant) {
        return madeToFail(settings, correct, c, method, variant, 300);
    }

    @Test
    void lazyInitialisation() {
        for (String v : new String[] {"VOLATILE", "VOLATILE_LOCAL", "SYNCHRONIZED", "HOLDER", "FINAL_FIELD"}) {
            noFailureIn(STRICT, "42 42", LazyInit.class, "race", v);
        }
        assertTrue(madeToFail(DEFAULT, "42 42", LazyInit.class, "race", "BROKEN").contains("0"));
        assertTrue(madeToFail(DEFAULT, "42 42", LazyInit.class, "race", "PUBLISH_EARLY").contains("0"));
        // Re-reading the field can see it go back to null, but only where plain reads needn't be coherent.
        noFailureIn(DEFAULT, "42 42", LazyInit.class, "race", "DOUBLE_READ");
        assertTrue(madeToFail(STRICT, "42 42", LazyInit.class, "race", "DOUBLE_READ").contains("NPE"));
    }

    @Test
    void finalFields() {
        for (String v : new String[] {"RELY_FINAL", "RELY_DEEP", "RELY_DEEP_CHAIN", "RELY_SUPER"}) {
            noFailureIn(STRICT, "42 42", FinalFields.class, "race", v);
        }
        assertTrue(madeToFail(DEFAULT, "42 42", FinalFields.class, "race", "RELY_PLAIN_SIBLING").contains("0"));
        // A reference that escaped the constructor, before the freeze or after, voids the guarantee.
        assertTrue(madeToFail(DEFAULT, "42 42", FinalFields.class, "race", "ESCAPE").contains("0"));
        assertTrue(madeToFail(DEFAULT, "42 42", FinalFields.class, "race", "ESCAPE_EARLY").contains("0"));
    }

    @Test
    void memoisation() {
        noFailureIn(STRICT, "1 1 calls=1", Memoize.class, "race", "FAITHFUL");
        assertTrue(madeToFail(DEFAULT, "1 1 calls=1", Memoize.class, "race", "RACY").contains("calls=2"));
        assertTrue(madeToFail(DEFAULT, "1 1 calls=1", Memoize.class, "race", "FLAG_FIRST").contains("null"));
        assertEquals("threw null calls=1", madeToFail(DEFAULT, "threw 2 calls=2", Memoize.class, "race", "CACHE_ON_EXCEPTION"));
    }

    @Test
    void aLatchOnLockSupport() {
        noFailureIn(STRICT, "ok ok", Latch.class, "scenario", "NONE");
        // Needs spurious wakeups to show: under 2026-12-minimal, without them, it never does. (2026-12-typical turns them on, and its
        // "ok early" is a real JVM's: HotSpot's park does return early.)
        noFailureIn(s -> s.edition(Edition.E2026_12_MINIMAL), "ok ok", Latch.class, "scenario", "NO_LOOP");
        assertTrue(madeToFail(STRICT, "ok ok", Latch.class, "scenario", "NO_LOOP", 2000).contains("early"));
        assertEquals("DEADLOCK", madeToFail(DEFAULT, "ok ok", Latch.class, "scenario", "LOST_WAKEUP"));
        // unpark and park give no happens-before: the woken waiter can miss the plain write and park for ever.
        assertEquals("DEADLOCK", madeToFail(DEFAULT, "ok ok", Latch.class, "scenario", "PLAIN_DONE"));
    }

    @Test
    void aMutexOnLockSupport() {
        noFailureIn(STRICT, "counter=9", ParkingMutex.class, "scenario", "NONE");
        assertEquals("DEADLOCK", madeToFail(DEFAULT, "counter=9", ParkingMutex.class, "scenario", "UNPARK_BEFORE_RELEASE"));
        assertEquals("DEADLOCK", madeToFail(DEFAULT, "counter=9", ParkingMutex.class, "scenario", "NO_REPUSH"));
    }

    @Test
    void aVarHandleRing() {
        noFailureIn(STRICT, "123456", SpscRing.class, "scenario", "NONE");
        for (String v : new String[] {"PLAIN_TAIL", "TAIL_FIRST", "PLAIN_HEAD_READ"}) {
            assertTrue(madeToFail(DEFAULT, "123456", SpscRing.class, "scenario", v).contains(SpscRing.STALE), v);
        }
    }

    @Test
    void anUnsafeLinkedQueue() {
        noFailureIn(STRICT, "ok", MpscLinkedQueue.class, "scenario", "NONE");
        assertTrue(madeToFail(DEFAULT, "ok", MpscLinkedQueue.class, "scenario", "PLAIN_LINK").contains("?"));
        // The JMM's letter: the dependency ordering 2026-12-typical gives keeps the consumer's read of the node's fields
        // after its read of the link, so the plain read of next shows only without it.
        assertTrue(madeToFail(s -> s.dependencyOrdering(false), "ok", MpscLinkedQueue.class, "scenario", "PLAIN_NEXT_READ").contains("?"));
        // Two producers link to the same previous tail; the consumer spins for ever waiting for the lost node.
        String lost = madeToFail(DEFAULT, "ok", MpscLinkedQueue.class, "scenario", "NON_ATOMIC_TAIL");
        assertTrue(lost.equals("STEP_LIMIT") || lost.contains("?"), lost);
    }
}

package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.ThreadSafeCollections;
import java.util.Set;
import java.util.stream.Collectors;
import nz.rd.determino.internal.sandbox.Program;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Test;

/**
 * java.util.concurrent's collections as THREAD_SAFE copies (the default): each call one step and a fence, waiting
 * (a take on an empty queue, a put on a full one, a lock another thread holds) a step of its own; and the program's
 * lambdas they run, stepped, under the run's model of the lock the JDK's code holds while it runs them
 * ({@code CopyBlocking}).
 */
class ThreadSafeTest {
    private static Scenario of(String method) {
        return Scenario.of(ThreadSafeCollections.class, method);
    }

    /** Every outcome within {@code departures} departures of the usual run, by label. */
    private static Set<String> outcomes(Scenario s, int departures) {
        return s.explore(departures, Reduction.NEEDED_DEPARTURES).outcomes().keySet();
    }

    private static Set<String> outcomes(String method) {
        return outcomes(of(method), 2);
    }

    @Test
    void computeOnOneKeyFromTwoThreadsNeverInterleavesInsideTheLambda() {
        assertEquals(Set.of("plain=2 k=2"), outcomes("computeOneKey"));
    }

    @Test
    void computeOnKeysInDifferentBinsMayInterleave() {
        assertEquals(Set.of("plain=2 a=1 b=1", "plain=1 a=1 b=1"), outcomes("computeTwoKeys"));
    }

    @Test
    void hashtableRunsEveryLambdaUnderItsOneMonitor() {
        assertEquals(Set.of("plain=2"), outcomes("hashtableTwoKeys"));
    }

    @Test
    void aSynchronizedWrapperRunsEveryLambdaUnderItsMutex() {
        assertEquals(Set.of("plain=2"), outcomes("synchronizedMapTwoKeys"));
    }

    /**
     * java.util.concurrent.locks is copied with the queues that wait on it, so the program's own ReentrantLock is a
     * THREAD_SAFE copy too (before, a call into it ended the run UNSUPPORTED unless java.util.concurrent was brought inside).
     */
    @Test
    void aProgramsReentrantLockExcludesAsOnAJvm() {
        assertEquals(Set.of("plain=2"), outcomes("reentrantLock"));
    }

    /** A deadlock by its kind alone; any other outcome by its label. */
    private static Set<String> kinds(String method) {
        return outcomes(method).stream()
                .map(o -> o.startsWith(Outcome.Kind.DEADLOCK.name()) ? Outcome.Kind.DEADLOCK.name() : o)
                .collect(Collectors.toSet());
    }

    @Test
    void lambdasThatComputeEachOthersKeysCanDeadlockAsOnAJvm() {
        assertEquals(Set.of("a=2 b=1", "a=1 b=2", "DEADLOCK"), kinds("crossedComputes"));
    }

    @Test
    void aLambdaThatTakesALockHeldByAThreadWaitingForItsBinCanDeadlock() {
        assertEquals(Set.of("k=2", "DEADLOCK"), kinds("lambdaTakesALock"));
    }

    /** JDK 21 throws "Recursive update"; the run gives whatever the JDK running it gives. */
    @Test
    void aLambdaThatReentersItsBinDoesWhatTheJdkDoes() {
        assertEquals(ThreadSafeCollections.reentersItsBin(), of("reentersItsBin").run(Oracle.usual()).label());
    }

    @Test
    void aCheckThenActAcrossTwoCallsIsFound() {
        assertEquals(Set.of("k=2", "k=1"), outcomes("checkThenAct"));
    }

    @Test
    void oneMergeIsOneOperation() {
        assertEquals(Set.of("k=2"), outcomes("merged"));
    }

    /**
     * The take parks in the run until the put unparks it; woken through the queue's own state, which no model sees, it
     * still sees what the producer wrote before its put (under the JMM, stale at three departures without
     * {@code JdkSync.resumed}).
     */
    @Test
    void takeOnAnEmptyQueueWaitsAndSeesWhatWasWrittenBeforeThePut() {
        for (MemoryModel model : MemoryModel.values()) {
            assertEquals(Set.of("got x data=42"), outcomes(of("takeWaits").memoryModel(model), 3), model.name());
        }
    }

    @Test
    void aProducerAndConsumerOnABoundedQueuePass() {
        assertEquals(Set.of("taken 1234"), outcomes(of("producerConsumer"), 3));
    }

    @Test
    void aPutPublishesWhatWasWrittenBeforeIt() {
        for (MemoryModel model : MemoryModel.values()) {
            assertEquals(Set.of("ok"), outcomes(of("publishedThroughAMap").memoryModel(model), 2), model.name());
        }
    }

    /** THREAD_SAFE classes are never reported by the concurrent-use check. */
    @Test
    void theConcurrentUseCheckNeverReportsThem() {
        for (String m : new String[] {"computeTwoKeys", "hashtableTwoKeys", "checkThenAct", "producerConsumer"}) {
            for (String o : outcomes(m)) {
                assertTrue(!o.startsWith(Outcome.Kind.CONCURRENT_USE.name()), m + ": " + o);
            }
        }
    }

    /**
     * A run that ends with a thread inside a copy's code unwinds it. JDK 21's AbstractQueuedSynchronizer.reacquire
     * catches any Error (the engine's unwinding one too) and retries after Unsafe.park: that park is the run's, so the
     * thread unwinds, where a real park left it retrying for ever, one host thread per run.
     */
    @Test
    void aThreadReacquiringALockWhenTheRunEndsUnwinds() throws InterruptedException {
        assertEquals(Set.of("DEADLOCK"), kinds("signalledWhileTheLockIsHeld"));
        long deadline = System.nanoTime() + 5_000_000_000L;
        Set<String> left;
        do {
            Thread.sleep(50);
            left = Thread.getAllStackTraces().entrySet().stream()
                    .filter(e -> java.util.Arrays.stream(e.getValue())
                            .anyMatch(f -> f.getClassName().contains("AbstractQueuedSynchronizer")
                                    && f.getClassName().startsWith("determino.surrogate.")))
                    .map(e -> e.getKey().getName())
                    .collect(Collectors.toSet());
        } while (!left.isEmpty() && System.nanoTime() < deadline);
        assertEquals(Set.of(), left);
    }
}

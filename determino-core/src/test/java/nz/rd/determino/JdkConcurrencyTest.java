package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.AtomicUpdaters;
import examples.jdk.BlockingQueues;
import examples.jdk.ConcurrentMaps;
import examples.jdk.CountDownLatchWait;
import examples.jdk.CyclicBarrierParties;
import examples.jdk.ExchangerPair;
import examples.jdk.ExecutorsAndFutures;
import examples.jdk.ParallelStreams;
import examples.jdk.PhaserPhases;
import examples.jdk.SemaphorePermits;
import examples.jdk.StampedAndRwLocks;
import examples.jdk.ThreadLocalRandoms;
import examples.jdk.TimedWaits;
import examples.jdk.TimerSchedule;
import examples.juc.TimedInvokes;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@code java.util.concurrent} inside the sandbox: the structures behave as their contracts say, and the same in
 * two runs. Under the maximal edition the package is inside; under the typical edition the locks and the blocking
 * queues are outside, reviewed, their waits the run's: what they do with time must still be right
 * ({@link #aTimedWaitOnAnOutsideConditionTimesOut}), which it did not before unstepped copies read the run's clock.
 */
class JdkConcurrencyTest {
    private static Outcome maximal(Class<?> test, String... args) {
        return Scenario.main(test, args).memoryModel(MemoryModel.X86_64).edition(Edition.E2026_12_MAXIMAL).run(Oracle.usual());
    }

    private static Outcome typical(Class<?> test, String... args) {
        return Scenario.main(test, args).memoryModel(MemoryModel.X86_64).edition(Edition.E2026_12_TYPICAL).run(Oracle.usual());
    }

    private static String usual(Class<?> test, String... args) {
        Outcome o = maximal(test, args);
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        return o.label();
    }

    @Test
    void synchronisersReleaseExactlyWhenTheyShould() {
        assertEquals("main=true ok=1 early=0 count=0", usual(CountDownLatchWait.class));
        assertEquals("passed=2 broken=0 maxConcurrentAtBarrier=2 waiting=0", usual(CyclicBarrierParties.class));
        assertEquals("maxInside=2 violations=0 permitsLeft=2", usual(SemaphorePermits.class));
        assertEquals("t1got=from2 t2got=from1", usual(ExchangerPair.class));
        assertEquals("0 0 1 main@1 1 terminated=true", usual(PhaserPhases.class));
    }

    @Test
    void queuesDeliverEverythingInOrderOfArrival() {
        assertEquals(
                "ArrayBlockingQueue=4950/100 LinkedBlockingQueue=4950/100 PriorityBlockingQueue=4950/100 LinkedTransferQueue=4950/100 LinkedBlockingDeque=4950/100 ",
                usual(BlockingQueues.class, "loop"));
        assertEquals("delay early=null at10ms=10 gotAt=50", usual(BlockingQueues.class, "delay"));
        assertEquals("sync=7", usual(BlockingQueues.class, "sync"));
    }

    @Test
    void mapsLocksAndAtomicsKeepTheirInvariants() {
        assertEquals("chm=5 total=400 skip=200 stotal=400 cow=[1, 2, 3] deque=[b, a] recursive=5", usual(ConcurrentMaps.class));
        assertEquals("badValidate=0 maxReaders=1 signalled=true heldByOther=false x=1", usual(StampedAndRwLocks.class));
        assertEquals("adder=2000 acc=6 up=2000 asr=1/2 cas=true amr=btrue ref=obj", usual(AtomicUpdaters.class));
    }

    @Test
    void executorsFuturesTimersAndPools() {
        assertEquals(
                "get=21 timeout cancelled=true invokeAll=3 terminated=true scheduled=5@30ms cf=14 anyOf=2 ExecutionException delayed=3",
                usual(ExecutorsAndFutures.class));
        assertEquals("runs=5 at=10,20,30,40,50,", usual(TimerSchedule.class));
        assertEquals("sum=49995000 seq=499500 sorted=true top=100 fjp=3 parallelism=2", usual(ParallelStreams.class));
    }

    /** Of each pool, called through {@code ExecutorService}: both a collection and a {@code TimeUnit} in one method. */
    @ParameterizedTest
    @ValueSource(strings = {"fixed", "single", "scheduled", "forkJoin", "virtual", "own"})
    @Tag("reproducer")
    void invokesWithATimeLimit(String pool) throws Exception {
        String jvm = (String) TimedInvokes.class.getMethod(pool).invoke(null);
        assertEquals("aaaaaatrue", jvm);
        assertEquals("FINISHED " + jvm, Scenario.of(TimedInvokes.class, pool).run(Oracle.usual()).toString());
    }

    @Test
    void threadLocalRandomComesFromTheRun() {
        // The host's ThreadLocalRandom seeds from the carrier, which is made fresh for each thread it carries: the
        // same values in two runs, as for every other source of randomness.
        assertEquals(usual(ThreadLocalRandoms.class), usual(ThreadLocalRandoms.class));
    }

    @Test
    void aTimedWaitOnAnOutsideConditionTimesOut() {
        // Under the typical edition the locks are outside the sandbox but their waits are the run's. A condition's
        // awaitNanos re-parks against a deadline it works out from System.nanoTime(): with the host's clock there,
        // each park moved the virtual clock 50 ms while 50 real ms had to pass, and a 50 ms wait took 297 s of the
        // run's time (a DelayQueue deadlocked). A copy reads the run's clock now.
        assertTrue(typical(TimedWaits.class, "condition").label().startsWith("awaitNanos left=0 took=50ms"), typical(TimedWaits.class, "condition").label());
        assertTrue(typical(TimedWaits.class, "conditionAwait").label().startsWith("await(50ms)=false took=50ms"));
        assertTrue(typical(TimedWaits.class, "sqPoll").label().startsWith("poll(50ms)=null took=50ms"));
        assertTrue(typical(TimedWaits.class, "objectWait").label().endsWith("took=50ms"));
        assertTrue(typical(TimedWaits.class, "parkNanos").label().endsWith("took=50ms"));
        assertEquals("delay early=null at10ms=10 gotAt=50", typical(BlockingQueues.class, "delay").label());
        // And under the maximal edition, where the locks are inside, the semaphore's too.
        assertTrue(maximal(TimedWaits.class, "semaphore").label().startsWith("tryAcquire(50ms)=false took=50ms"));
    }

    @Test
    void underTheTypicalEditionTheSynchronisersRunAsWithEverythingInside() {
        for (Class<?> c : new Class<?>[] {CountDownLatchWait.class, CyclicBarrierParties.class, SemaphorePermits.class, ExchangerPair.class, PhaserPhases.class}) {
            Outcome o = typical(c);
            assertEquals(Outcome.Kind.FINISHED, o.kind(), c.getSimpleName() + ": " + o.label());
            assertEquals(maximal(c).label(), o.label(), c.getSimpleName());
        }
    }

    /** A preview API, so by reflection here: its copy failed with an IllegalAccessError of the JDK's. */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void structuredTaskScopeIsRefusedByName() {
        for (Edition edition : new Edition[] {Edition.E2026_12_TYPICAL, Edition.E2026_12_MAXIMAL}) {
            Outcome o = Scenario.of(examples.env.HostStatics.class, "openAScope").edition(edition).run(Oracle.usual());
            assertEquals(Outcome.Kind.UNSUPPORTED, o.kind(), o.label());
            assertTrue(o.detail().contains("StructuredTaskScope"), o.detail());
        }
    }

    /**
     * An accepted gap. The run's copy of the pool isn't the JVM's own code, as the JDK's is, so it is one more domain in the
     * context that its threads run with. Only a security manager uses those, which JDK 24 took out; hiding the copies from
     * it would take a hook of its own.
     */
    @Test
    void aPrivilegedFactorysThreadsHaveOneMoreDomain() throws Exception {
        assertEquals("same true", examples.jdk.PrivilegedThreads.sameContext());
        assertEquals(
                Runtime.version().feature() < 24 ? "same false" : "same true", // Since 24 no context has any domains.
                Scenario.of(examples.jdk.PrivilegedThreads.class, "sameContext").run(Oracle.usual()).label());
    }
}

package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The JDK's users of the common ForkJoinPool run inside the run, on its own common pool (with java.util.concurrent
 * inside), sized by {@link Sandbox#processors}: parallel streams, Arrays.parallel*, CompletableFuture's async methods,
 * ConcurrentHashMap's bulk operations. The answers are a plain JVM's ({@code ParallelWork.main}); which threads took
 * part varies with the schedule, as it does on a JVM.
 */
class CommonPoolTest {
    private static Scenario scenario(String method) {
        return Scenario.of(examples.jdk.ParallelWork.class, method).treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).processors(4);
    }

    /** The answer, after checking the run finished and only main and the common pool's workers did the work. */
    private static String answer(Outcome o, Set<String> by) {
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.kind() + " " + o.label());
        assertTrue(o.uncaught().isEmpty(), o.uncaught().toString());
        String label = o.label();
        int at = label.lastIndexOf(" by=[");
        String who = label.substring(at + " by=[".length(), label.length() - 1);
        for (String name : who.split(", ")) {
            assertTrue(name.equals("main") || name.equals("worker") || name.isEmpty(), label);
            by.add(name);
        }
        return label.substring(0, at);
    }

    private static void check(String method, String expected, boolean workersTakePart) {
        Set<String> by = new TreeSet<>();
        assertEquals(expected, answer(scenario(method).run(Oracle.usual()), by));
        for (int seed = 1; seed <= 4; seed++) {
            assertEquals(expected, answer(scenario(method).run(Oracle.random(seed, 0.3)), by), "seed " + seed);
        }
        if (workersTakePart) {
            assertTrue(by.contains("worker"), method + ": only " + by);
        }
    }

    @Test
    void theCommonPoolIsSizedByTheProcessors() {
        assertEquals("processors=4 common=3 pool=3", scenario("pool").run(Oracle.usual()).label());
    }

    @Test
    void aParallelStreamRunsOnTheRunsCommonPool() {
        // Was: LOST_CONTROL, its work on the host's common pool.
        check("parallelStream", "sum=9900 parallel=true", true);
        check("rangeParallel", "sum=166833 joined=0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19", true);
        check("sortedParallel", "sorted=true n=300", false);
    }

    @Test
    void aStreamTheJdkMadeKeepsItsCloseActionsAndOrder() {
        assertEquals("n=3 closed=[a, b] order=[30, 10, 20] parallel=false", scenario("closes").run(Oracle.usual()).label());
    }

    @Test
    void theStreamCopiesMakeUnmodifiableLists() {
        // Was: IllegalAccessError, the copy of ReferencePipeline.toList reaching jdk.internal.access.JavaUtilCollectionAccess.
        Outcome o = scenario("unmodifiable").run(Oracle.usual());
        assertEquals("a=[6, 2, 4] b=50,49 c=[1, 2, 3] d=[1, 2] e={1=1, 2=4} nulls=[1, null] refused=yes", o.label(), o.kind() + " " + o.uncaught());
    }

    /** The heap in use after collections, in MB. */
    private static long heapAfterGc() throws InterruptedException {
        long least = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            System.gc();
            Thread.sleep(100);
            least = Math.min(least, java.lang.management.ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed() >> 20);
        }
        return least;
    }

    @Test
    void runsWithStreamCopiesAreNotKept() throws InterruptedException {
        // Was: about 1.7 MB more after each run (the hooks kept each run's copies, and through them its classes, in a
        // map whose values reached its keys), 76 MB after these 45: the full suite ran out of heap.
        for (int i = 0; i < 3; i++) {
            scenario("parallelStream").run(Oracle.random(i, 0.3));
        }
        long before = heapAfterGc();
        for (int i = 0; i < 45; i++) {
            scenario("parallelStream").run(Oracle.random(i, 0.3));
        }
        long after = heapAfterGc();
        assertTrue(after - before < 30, "heap after collections went from " + before + " MB to " + after + " MB");
    }

    @Test
    void aRandomsParallelStreamRunsOnTheRunsCommonPool() {
        check("randoms", "count=200 limited=200", true);
    }

    @Test
    void arraysParallelMethodsRunOnTheRunsCommonPool() {
        check("arrays", "first=100 prefix=4950 longs=56 sorted=true small=[1, 2, 3, 4, 5]", true);
    }

    @Test
    @Tag("reproducer")
    void arraysParallelMethodsReadWhatTheThreadStored() {
        // Was: 133 as well, under X86_64: sorted in memory while the store waited in the thread's buffer.
        for (MemoryModel model : MemoryModel.values()) {
            assertEquals(
                    Set.of("233"),
                    scenario("sortedAfterAStore")
                            .memoryModel(model)
                            .explore(2, Reduction.NEEDED_DEPARTURES)
                            .outcomes()
                            .keySet(),
                    model::toString);
        }
    }

    @Test
    void completableFuturesAsyncMethodsRunOnTheRunsCommonPool() {
        check("completableFutures", "value=ab runs=1", true);
    }

    @Test
    void concurrentHashMapsBulkOperationsRunOnTheRunsCommonPool() {
        check("mapBulk", "seen=200 sum=19900 found=150", true);
    }

    @Test
    @Tag("reproducer")
    void arraysParallelMethodsAreRefusedWithThePoolOutside() {
        // Was: LOST_CONTROL or finished, by the host's timing.
        for (String method : new String[] {"setsAll", "prefixes", "sortsMany"}) {
            Outcome o = JdkGroups.outside(Scenario.of(examples.jdk.ParallelWork.class, method)).run(Oracle.usual());
            assertTrue(o.label().startsWith("UNSUPPORTED(java.util.Arrays.parallel"), method + ": " + o.label());
        }
        assertEquals(
                "1 16 1 3 -1",
                JdkGroups.outside(Scenario.of(examples.jdk.ParallelWork.class, "fewEnough")).run(Oracle.usual()).label());
        assertEquals("1 16 1 3 -1", examples.jdk.ParallelWork.fewEnough());
    }

    /** Before: finished if the caller did all the work, LOST_CONTROL if a thread of the host's pool took some. */
    @Test
    @Tag("reproducer")
    void concurrentHashMapsBulkOperationsAreRefusedWithThePoolOutside() {
        for (String kind : new String[] {"forEach", "searchKeys", "reduceValuesToLong", "reduceEntries", "forEachKey"}) {
            Outcome o = JdkGroups.outside(Scenario.of(examples.jdk.ParallelWork.class, "mapBulkBy", kind)).run(Oracle.usual());
            assertTrue(o.label().startsWith("UNSUPPORTED(java.util.concurrent.ConcurrentHashMap." + kind + " "), o.label());
        }
        assertEquals(
                "200 19900 1",
                JdkGroups.outside(Scenario.of(examples.jdk.ParallelWork.class, "mapBulkOnTheCaller")).run(Oracle.usual()).label());
        assertEquals("200 19900 1", examples.jdk.ParallelWork.mapBulkOnTheCaller());
    }

    /** Before: LOST_CONTROL, or finished where the caller did all the work. */
    @Test
    @Tag("reproducer")
    void aRandomsParallelStreamIsRefusedWithThePoolOutside() {
        for (String of : new String[] {"SplittableRandom", "Random"}) {
            String label = JdkGroups.outside(Scenario.of(examples.jdk.ParallelWork.class, "randomsBy", of)).run(Oracle.usual()).label();
            assertTrue(label.startsWith("UNSUPPORTED(a parallel stream from "), of + ": " + label);
        }
    }
}

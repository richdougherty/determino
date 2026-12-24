package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import nz.rd.determino.internal.engine.toy.Toy;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Progress;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * A search on several threads ({@link Explorer.Setup#threads}) gives the result the search on one thread gives,
 * whatever order its runs end in.
 */
class ParallelSearchTest {
    private static final long MS = 1_000_000;

    /** Everything a result says but how long it took, with each outcome found as text (what it threw is an object). */
    static Map<String, Object> view(SearchResult r) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("labels", List.copyOf(r.outcomes().keySet()));
        v.put("schedules", r.schedules());
        Map<String, String> found = new LinkedHashMap<>();
        r.outcomes().forEach((label, o) -> found.put(label, describe(o)));
        v.put("found", found);
        v.put("races", r.races());
        v.put("runs", r.runs());
        v.put("pruned", r.pruned());
        v.put("recovered", r.recovered());
        v.put("recoveryRuns", r.recoveryRuns());
        v.put("complete", r.complete());
        v.put("stopped", r.stopped());
        v.put("bound", r.bound());
        v.put("reduction", r.reduction());
        return v;
    }

    private static String describe(Outcome o) {
        return o.label() + " | " + o.kind() + " | " + o.detail() + " | " + o.output() + " | " + o.schedule() + " | "
                + o.steps() + " | " + o.choices() + " | " + o.virtualNanos() + " | " + o.thrown() + " | " + o.uncaught()
                + " | " + o.stall() + " | " + o.stallRules() + " | " + o.assumed();
    }

    private static void assertSameOnFourThreads(String what, Body program, int bound, Reduction reduction) {
        assertSameOnFourThreads(what, program, bound, reduction, Integer.MAX_VALUE, c -> c);
    }

    private static void assertSameOnFourThreads(
            String what,
            Body program,
            int bound,
            Reduction reduction,
            int maxRuns,
            UnaryOperator<Config> configure) {
        SearchResult one = Explorer.of(program)
                .bound(bound)
                .reduction(reduction)
                .maxRuns(maxRuns)
                .configure(configure)
                .run();
        for (int i = 0; i < 3; i++) { // Again, for the runs to end in other orders.
            SearchResult four = Explorer.of(program)
                    .bound(bound)
                    .reduction(reduction)
                    .maxRuns(maxRuns)
                    .configure(configure)
                    .threads(4)
                    .run();
            assertEquals(view(one), view(four), what + ", bound " + bound + ", " + reduction + ", attempt " + i);
        }
    }

    private static final Reduction[] REDUCTIONS = {
        Reduction.NONE, Reduction.NEEDED_DEPARTURES
    };

    @Test
    void storeBufferingGivesTheSameResultOnFourThreadsAsOnOne() {
        for (int bound = 1; bound <= 3; bound++) {
            for (Reduction r : REDUCTIONS) {
                assertSameOnFourThreads("SC", Programs.storeBuffering(Toy::sc, false), bound, r);
                assertSameOnFourThreads("TSO", Programs.storeBuffering(Toy::tso, false), bound, r);
            }
        }
    }

    @Test
    void theRacyCounterGivesTheSameResultOnFourThreadsAsOnOne() {
        for (int bound = 1; bound <= 3; bound++) {
            for (Reduction r : REDUCTIONS) {
                assertSameOnFourThreads("racy counter", Programs.racyCounter(2), bound, r);
            }
        }
    }

    @Test
    void theLeaseTimeoutGivesTheSameResultOnFourThreadsAsOnOne() {
        for (int bound = 1; bound <= 3; bound++) {
            for (Reduction r : REDUCTIONS) {
                assertSameOnFourThreads(
                        "lease",
                        Programs.leaseTimeout(10 * MS, 12 * MS),
                        bound,
                        r,
                        Integer.MAX_VALUE,
                        c -> c.busyTime(true));
            }
        }
    }

    @Test
    void randomProgramsGiveTheSameResultOnFourThreadsAsOnOne() {
        for (long seed = 1; seed <= 4; seed++) {
            for (int bound = 1; bound <= 3; bound++) {
                for (Reduction r : REDUCTIONS) {
                    assertSameOnFourThreads(
                            "random " + seed + " SC", Programs.random(seed, 3, 2, 2, Toy::sc), bound, r);
                    assertSameOnFourThreads(
                            "random " + seed + " TSO", Programs.random(seed, 2, 3, 2, Toy::tso), bound, r);
                }
            }
        }
    }

    @Test
    void sleepSetsWithoutABoundGiveTheSameResultOnFourThreadsAsOnOne() {
        assertSameOnFourThreads(
                "SB SLEEP_SETS",
                Programs.storeBuffering(Toy::tso, false),
                Integer.MAX_VALUE,
                Reduction.SLEEP_SETS);
        assertSameOnFourThreads(
                "random SLEEP_SETS",
                Programs.random(7, 2, 3, 2, Toy::sc),
                Integer.MAX_VALUE,
                Reduction.SLEEP_SETS);
    }

    /** With a run limit, the same first runs in depth-first order: the same outcomes and counts, and the limit named. */
    @Test
    void aRunLimitCountsTheSameFirstRunsOnFourThreadsAsOnOne() {
        Body p = Programs.racyCounter(2);
        for (int maxRuns : new int[] {1, 2, 5, 17, 40, 100}) {
            for (Reduction r : REDUCTIONS) {
                assertSameOnFourThreads("racy counter, maxRuns " + maxRuns, p, 3, r, maxRuns, c -> c);
            }
        }
        SearchResult r = Explorer.of(p).bound(3).maxRuns(17).threads(4).run();
        assertFalse(r.complete());
        assertEquals(17, r.runs());
        assertEquals("the limit of 17 runs", r.stopped());
    }

    /**
     * {@link Explorer.Setup#until} stops at the first run, in depth-first order, that gives what it wants, and hands
     * that run back; on four threads it is the same run, after the same runs. If no run gives it, the search is the
     * whole search.
     */
    @Test
    void untilStopsAtTheFirstRunSoughtOnFourThreadsAsOnOne() {
        Body p = Programs.storeBuffering(Toy::tso, false);
        SearchResult all = Explorer.of(p).bound(3).run();
        assertTrue(all.outcomes().containsKey("0 0"), all.summary());
        SearchResult one = Explorer.of(p).bound(3).until(o -> o.label().equals("0 0")).run();
        assertEquals("0 0", one.sought().orElseThrow().label());
        assertEquals(one.sought().get().schedule(), one.schedules().get("0 0"));
        assertFalse(one.complete());
        assertEquals("the first run sought", one.stopped());
        assertTrue(one.runs() < all.runs(), one.runs() + " runs of " + all.runs());
        assertTrue(one.summary().startsWith("Found the run sought (0 0)"), one.summary());
        for (int i = 0; i < 3; i++) {
            SearchResult four = Explorer.of(p).bound(3).until(o -> o.label().equals("0 0")).threads(4).run();
            assertEquals(view(one), view(four), "attempt " + i);
            assertEquals("0 0", four.sought().orElseThrow().label());
        }
        SearchResult none = Explorer.of(p).bound(3).until(o -> o.label().equals("2 2")).run();
        assertTrue(none.sought().isEmpty());
        assertTrue(none.complete(), none.summary());
        assertEquals(view(all), view(none));
    }

    /** A limit exactly the number of runs there are doesn't stop the search, on four threads as on one. */
    @Test
    void aRunLimitOfExactlyEveryRunLeavesTheSearchComplete() {
        Body p = Programs.storeBuffering(Toy::tso, false);
        int all = Explorer.of(p).bound(2).run().runs();
        SearchResult r = Explorer.of(p).bound(2).maxRuns(all).threads(4).run();
        assertTrue(r.complete(), r.summary());
        assertEquals(all, r.runs());
    }

    @Test
    void aTimeLimitStopsASearchOnFourThreadsAndSaysSo() {
        SearchResult r = Explorer.of(Programs.random(3, 3, 4, 2, Toy::tso)) // tens of thousands of runs
                .bound(5)
                .reduction(Reduction.NONE)
                .maxTime(Duration.ofMillis(300))
                .threads(4)
                .run();
        assertFalse(r.complete());
        assertEquals("the time limit of 300 ms", r.stopped());
        assertTrue(r.runs() > 0, r.summary());
    }

    /** Progress is reported from the calling thread, one call at a time, as the search on one thread does. */
    @Test
    void progressIsReportedOnTheCallingThreadOneCallAtATime() {
        Thread caller = Thread.currentThread();
        AtomicInteger inside = new AtomicInteger();
        List<String> wrong = new ArrayList<>();
        List<Progress> seen = new ArrayList<>();
        Explorer.of(Programs.racyCounter(2))
                .bound(3)
                .threads(4)
                .onProgress(Duration.ofMillis(1), p -> {
                    if (inside.incrementAndGet() != 1) {
                        wrong.add("two at once");
                    }
                    if (Thread.currentThread() != caller) {
                        wrong.add("on " + Thread.currentThread().getName());
                    }
                    seen.add(p);
                    inside.decrementAndGet();
                })
                .run();
        assertEquals(List.of(), wrong);
        assertFalse(seen.isEmpty());
        for (int i = 1; i < seen.size(); i++) {
            assertTrue(seen.get(i - 1).runs() <= seen.get(i).runs(), seen.toString());
        }
    }

    /** Threads 0 (or less) means one a processor: still the same result. */
    @Test
    void zeroThreadsMeansOneAProcessorAndTheSameResult() {
        Body p = Programs.storeBuffering(Toy::tso, false);
        assertEquals(
                view(Explorer.of(p).bound(2).run()),
                view(Explorer.of(p).bound(2).threads(0).run()));
    }

    /**
     * Not slower on four threads than on one, by much: a search of a few thousand runs. The speed-up isn't asserted
     * (other builds share the machine), only that the parallel search doesn't serialise or stall.
     */
    @Test
    void aSearchOfThousandsOfRunsIsNotMuchSlowerOnFourThreads() {
        assumeTrue(Runtime.getRuntime().availableProcessors() >= 4, "fewer than 4 processors");
        Body p = Programs.random(3, 3, 4, 2, Toy::tso);
        Explorer.Setup one = Explorer.of(p).bound(3).reduction(Reduction.NONE);
        one.run(); // warm up
        long t0 = System.nanoTime();
        SearchResult r1 = one.run();
        long t1 = System.nanoTime();
        SearchResult r4 = Explorer.of(p)
                .bound(3)
                .reduction(Reduction.NONE)
                .threads(4)
                .run();
        long t4 = System.nanoTime();
        assertTrue(r1.runs() >= 2000, r1.summary());
        assertEquals(view(r1), view(r4));
        double sequential = (t1 - t0) / 1e6, parallel = (t4 - t1) / 1e6;
        System.out.printf(
                "ParallelSearchTest: %d runs: %.0f ms on one thread, %.0f ms on four (x%.2f)%n",
                r1.runs(), sequential, parallel, sequential / parallel);
        assertTrue(parallel < sequential * 3 + 2000, "one thread " + sequential + " ms, four " + parallel + " ms");
    }
}

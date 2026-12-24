package nz.rd.determino.bench;

import nz.rd.determino.Edition;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.Scenario;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * A fixed search to time and profile: runs only with {@code -Dbench=...} (scripts/profile-search.sh). Each line it
 * prints ({@code BENCH ...}) is one search: runs, pruned, outcomes and time, so a change to the engine or the sandbox
 * can be measured the same way before and after.
 *
 * <ul>
 *   <li>{@code -Dbench=Litmus.ISA2_data,ThreeThread.SB}: the examples (a class of {@code examples.litmus}, then a method)
 *   <li>{@code -Dbench.models=X86_64,SEQUENTIAL}, {@code -Dbench.bound=3}, {@code -Dbench.threads=1},
 *       {@code -Dbench.repeat=1} (the first repeat includes start-up: compare the later ones)
 * </ul>
 */
class SearchBench {
    /** The CPU time of every thread in the JVM so far. */
    private static long cpuNanos() {
        java.lang.management.ThreadMXBean b = java.lang.management.ManagementFactory.getThreadMXBean();
        long sum = 0;
        for (long id : b.getAllThreadIds()) {
            long t = b.getThreadCpuTime(id);
            sum += Math.max(0, t);
        }
        return sum;
    }

    /** The bytes every live thread has allocated so far: steadier than time from one try to the next. */
    private static long allocatedBytes() {
        com.sun.management.ThreadMXBean b =
                (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long sum = 0;
        for (long id : b.getAllThreadIds()) {
            sum += Math.max(0, b.getThreadAllocatedBytes(id));
        }
        return sum;
    }

    @Test
    @EnabledIfSystemProperty(named = "bench", matches = ".+")
    void bench() throws Exception {
        String[] tests = System.getProperty("bench").split(",");
        String[] models = System.getProperty("bench.models", "X86_64,SEQUENTIAL").split(",");
        int bound = Integer.getInteger("bench.bound", 3);
        int threads = Integer.getInteger("bench.threads", 1);
        int repeat = Integer.getInteger("bench.repeat", 1);
        for (int i = 0; i < repeat; i++) {
            for (String t : tests) {
                int dot = t.indexOf('.');
                Class<?> c = Class.forName("examples.litmus." + t.substring(0, dot));
                for (String m : models) {
                    nz.rd.determino.internal.engine.EngineStats.reset();
                    long cpu0 = cpuNanos();
                    long alloc0 = allocatedBytes();
                    SearchResult r = Scenario.of(c, t.substring(dot + 1))
                            .edition(Edition.E2026_12_MINIMAL)
                            .memoryModel(MemoryModel.valueOf(m))
                            .search()
                            .bound(bound)
                            .reduction(Reduction.NEEDED_DEPARTURES)
                            .maxRuns(1_000_000)
                            .threads(threads)
                            .run();
                    long runs = Math.max(1, nz.rd.determino.internal.engine.EngineStats.RUNS.sum());
                    System.out.printf("BENCH %s %s bound=%d threads=%d repeat=%d runs=%d pruned=%d outcomes=%d ms=%d us/run=%d"
                                    + " cpu-us/run=%d kb/run=%d steps/run=%d hand-offs/run=%d%n",
                            t, m, bound, threads, i, r.runs(), r.pruned(), r.outcomes().size(), r.elapsed().toMillis(),
                            r.elapsed().toNanos() / 1000 / Math.max(1, r.runs()),
                            (cpuNanos() - cpu0) / 1000 / runs,
                            (allocatedBytes() - alloc0) / 1024 / runs,
                            nz.rd.determino.internal.engine.EngineStats.STEPS.sum() / runs,
                            nz.rd.determino.internal.engine.EngineStats.HAND_OFFS.sum() / runs);
                }
            }
        }
    }
}

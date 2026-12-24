package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Search;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * A scenario's search on several threads ({@link Search#threads}) gives the result its search on one thread
 * gives: runs of a scenario made at once share its program's rewritten classes and sites, and nothing else.
 */
class ParallelSearchTest {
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
        return v;
    }

    private static String describe(Outcome o) {
        return o.label() + " | " + o.kind() + " | " + o.detail() + " | " + o.output() + " | " + o.schedule() + " | "
                + o.steps() + " | " + o.choices() + " | " + o.virtualNanos() + " | " + o.thrown() + " | " + o.uncaught()
                + " | " + o.stall() + " | " + o.stallRules() + " | " + o.assumed();
    }

    private static final List<Class<?>> EXAMPLES = List.of(
            examples.LostUpdate.class,
            examples.StoreBuffering.class,
            examples.DoubleCheckedLocking.class,
            examples.Deadlock.class);

    private static Scenario scenario(Class<?> example, MemoryModel model) {
        return Scenario.main(example).edition(Edition.E2026_12_TYPICAL).memoryModel(model);
    }

    private static SearchResult search(Scenario s, int bound, int threads) {
        return s.search().bound(bound).threads(threads).run();
    }

    private static void assertSameOnFourThreads(MemoryModel model, int bound) {
        for (Class<?> example : EXAMPLES) {
            // A scenario of its own for each search, so that each starts with no class rewritten.
            SearchResult one = search(scenario(example, model), bound, 1);
            for (int i = 0; i < 2; i++) {
                SearchResult four = search(scenario(example, model), bound, 4);
                assertEquals(view(one), view(four), example.getSimpleName() + ", " + model + ", attempt " + i);
            }
            // And with the classes already rewritten by an earlier search of the same scenario.
            Scenario shared = scenario(example, model);
            search(shared, bound, 4);
            assertEquals(view(one), view(search(shared, bound, 4)), example.getSimpleName() + " again");
        }
    }

    @Test
    void examplesGiveTheSameResultOnFourThreadsUnderSequentialConsistency() {
        assertSameOnFourThreads(MemoryModel.SEQUENTIAL, 2);
    }

    @Test
    void examplesGiveTheSameResultOnFourThreadsUnderX86() {
        assertSameOnFourThreads(MemoryModel.X86_64, 2);
    }

    @Test
    void aRunLimitCountsTheSameFirstRunsOnFourThreads() {
        Scenario s = scenario(examples.DoubleCheckedLocking.class, MemoryModel.X86_64);
        SearchResult one = s.search().bound(2).maxRuns(30).run();
        SearchResult four = s.search().bound(2).maxRuns(30).threads(4).run();
        assertFalse(four.complete());
        assertEquals(30, four.runs());
        assertEquals(view(one), view(four));
    }

    /** Two scenarios searched at the same time, from two host threads, each on four: each gives its own result. */
    @Test
    void twoScenariosSearchedAtOnceEachGiveTheirSequentialResult() {
        Scenario a = scenario(examples.DoubleCheckedLocking.class, MemoryModel.X86_64);
        Scenario b = scenario(examples.StoreBuffering.class, MemoryModel.X86_64);
        Map<String, Object> aAlone = view(search(scenario(examples.DoubleCheckedLocking.class, MemoryModel.X86_64), 2, 1));
        Map<String, Object> bAlone = view(search(scenario(examples.StoreBuffering.class, MemoryModel.X86_64), 2, 1));
        for (int threads : new int[] {1, 4}) {
            CompletableFuture<SearchResult> ra = CompletableFuture.supplyAsync(() -> search(a, 2, threads));
            CompletableFuture<SearchResult> rb = CompletableFuture.supplyAsync(() -> search(b, 2, threads));
            assertEquals(aAlone, view(ra.join()), "DoubleCheckedLocking, " + threads + " threads");
            assertEquals(bAlone, view(rb.join()), "StoreBuffering, " + threads + " threads");
        }
        assertTrue(bAlone.get("labels") instanceof List<?> l && l.size() > 1, bAlone.toString()); // "0 0" among them
    }
}

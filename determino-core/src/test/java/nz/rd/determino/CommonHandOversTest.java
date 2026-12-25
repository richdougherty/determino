package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.threads.CommonHandOvers;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * What a new user's program does first, by default settings: one thread fills something plain, and another uses it once told.
 * A search that reports any of these cries wolf.
 */
class CommonHandOversTest {
    /** Pools take thousands of runs to search to the end; a false report has come within the first few. */
    private static final int RUNS = 500;

    private static Set<String> outcomes(String method, String how) {
        SearchResult r = Scenario.of(CommonHandOvers.class, method, how)
                .memoryModel(MemoryModel.X86_64)
                .search()
                .bound(1)
                .maxRuns(RUNS)
                .run();
        return r.outcomes().keySet();
    }

    @Test
    void whatIsHandedOverIsSeenAndNothingIsReported() {
        List<String> wrong = new ArrayList<>();
        for (String channel : CommonHandOvers.CHANNELS) {
            Set<String> found = outcomes("told", channel);
            if (!found.contains("[7] 7") || !Set.of("-", "[7] 7").containsAll(found)) {
                wrong.add(channel + ": " + found);
            }
        }
        for (String how : CommonHandOvers.THREADS) {
            Set<String> found = outcomes("ran", how);
            if (!found.contains("[7] 7") || !Set.of("-", "[7] 7").containsAll(found)) {
                wrong.add(how + ": " + found);
            }
        }
        assertEquals(List.of(), wrong);
    }

    /** Told by a plain field, which hands nothing over: the test above could fail. */
    @Test
    void whatIsNotHandedOverIsReported() {
        Set<String> found = outcomes("told", "nothing");
        assertTrue(found.stream().anyMatch(o -> o.contains("CONCURRENT_USE")), found.toString());
    }
}

package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.threads.ThreadAsks;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * What a thread is asked by another ({@code getName}, {@code getPriority}, {@code getStackTrace}) is a step: it was none, so
 * no search found the run where the change falls between it and what the asker did before.
 */
@Tag("reproducer")
class ThreadAsksTest {
    private static Set<String> found(String what) {
        Set<String> found = null;
        for (Reduction r : new Reduction[] {Reduction.NONE, Reduction.NEEDED_DEPARTURES}) {
            SearchResult s = Scenario.of(ThreadAsks.class, "run", what)
                    .memoryModel(MemoryModel.SEQUENTIAL)
                    .search()
                    .bound(2)
                    .maxRuns(20_000)
                    .reduction(r)
                    .run();
            assertTrue(s.complete(), s::summary);
            assertTrue(found == null || found.equals(s.outcomes().keySet()), () -> s.outcomes().toString());
            found = new TreeSet<>(s.outcomes().keySet());
        }
        return found;
    }

    @ParameterizedTest
    @CsvSource({
        "name, before, after",
        "toString, false, true",
        "priority, 5, 7",
        "loader, false, true",
        "daemon, false, true",
        "System.in, false, true",
    })
    void whatAThreadIsAskedRacesWithItsChange(String what, String before, String after) {
        assertEquals(new TreeSet<>(Set.of("0 " + before, "1 " + before, "0 " + after, "1 " + after)), found(what));
    }

    /** The other thread writes 1, then 2 and 3 in {@code inside}: it stands at its next write, or has ended. */
    @Test
    void aThreadsStackIsAskedForAtAStepOfItsOwn() {
        assertEquals(new TreeSet<>(Set.of("0 false", "0 true", "1 true", "2 true", "3 false")), found("stack"));
    }
}

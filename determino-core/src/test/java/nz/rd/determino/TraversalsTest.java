package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.Traversals;
import java.util.Set;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@code forEach}, {@code removeIf}, a stream: the JDK's code goes through a concurrent collection, unseen, and runs the
 * program's on each element. As in a loop over it, another thread may come between two, and what it put there happens before
 * it is found ({@code JdkCalls.traversed}).
 */
@Tag("reproducer")
class TraversalsTest {
    /** What a search within two departures finds, the same with every run made. */
    private static Set<String> found(String method, Object... args) {
        Scenario s = Scenario.of(Traversals.class, method, args);
        SearchResult all = s.search().bound(2).reduction(Reduction.NONE).run();
        SearchResult needed = s.search().bound(2).run();
        assertTrue(all.complete() && needed.complete(), all::summary);
        assertEquals(all.outcomes().keySet(), needed.outcomes().keySet());
        return needed.outcomes().keySet();
    }

    private static final Set<String> WITH_OR_WITHOUT = Set.of("[1, 2]", "[1, 2, 3]");

    @ParameterizedTest
    @ValueSource(
            strings = {
                "linked queue",
                "linked deque",
                "blocking queue",
                "blocking deque",
                "transfer queue",
                "array queue",
                "priority queue",
                "skip list",
                "hash set"
            })
    void whatIsAddedMeanwhileIsWholeIfFound(String kind) {
        String[] all = {"loop", "forEach", "forEachRemaining", "removeIf", "stream", "map", "unmodifiable"};
        String[] two = {"forEach", "stream"}; // A run with a LinkedTransferQueue takes some 20 times as long.
        for (String how : kind.equals("transfer queue") ? two : all) {
            Set<String> found = Scenario.of(Traversals.class, "found", kind, how)
                    .search()
                    .bound(2)
                    .run()
                    .outcomes()
                    .keySet();
            assertTrue(WITH_OR_WITHOUT.containsAll(found) && found.contains("[1, 2, 3]"), () -> how + ": " + found);
        }
    }

    /** Of 0 and then 2 added, a traversal that is past 0's place finds 2 alone, as a loop does. */
    @ParameterizedTest
    @ValueSource(strings = {"loop", "forEach", "forEachRemaining", "removeIf", "stream", "map", "unmodifiable"})
    void anotherThreadMayComeBetweenTwoElements(String how) {
        assertEquals(Set.of("[1]", "[0, 1]", "[1, 2]", "[0, 1, 2]"), found("second", how));
    }

    @ParameterizedTest
    @CsvSource({
        "linked queue, count",
        "linked queue, toList",
        "linked queue, findFirst",
        "linked queue, iterator",
        "linked deque, toList",
        "blocking queue, toList",
        "blocking deque, toList",
        "transfer queue, toList",
        "array queue, findFirst",
        "array queue, iterator",
        "priority queue, toList",
    })
    void aStreamLooksWhereItRunsNotWhereItIsMade(String kind, String end) {
        assertEquals(Set.of("0", "1"), found("late", kind, end));
    }

    @Test
    void whatAClassValueComputesIsPublished() {
        assertEquals(Set.of("1 true"), found("classValue"));
    }
}

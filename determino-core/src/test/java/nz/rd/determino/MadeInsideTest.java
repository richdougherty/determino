package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.MadeInside;
import java.util.Set;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What the program does in a function that a concurrent collection calls ({@code computeIfAbsent}'s) happens before what
 * another thread does that finds the result there ({@code JdkSync.goesOn}).
 */
@Tag("reproducer")
class MadeInsideTest {
    /** What a search within two departures finds, the same with every run made. */
    private static Set<String> found(Scenario s) {
        SearchResult all = s.search().bound(2).reduction(Reduction.NONE).run();
        SearchResult needed = s.search().bound(2).run();
        assertTrue(all.complete() && needed.complete(), all::summary);
        assertEquals(all.outcomes().keySet(), needed.outcomes().keySet());
        return needed.outcomes().keySet();
    }

    @ParameterizedTest
    @CsvSource({
        "hash, computeIfAbsent, none",
        "hash, compute, none",
        "hash, computeIfPresent, 0",
        "hash, merge, 0",
        "hash, replaceAll, 0",
        "skip list, computeIfAbsent, none",
        "skip list, compute, none",
        "skip list, computeIfPresent, 0",
        "skip list, merge, 0",
        "skip list, replaceAll, 0",
        "sub-map, computeIfAbsent, none",
        "sub-map, replaceAll, 0",
    })
    void aListMadeInAMapsFunctionIsWhole(String map, String call, String before) {
        assertEquals(Set.of(before, "2"), found(Scenario.of(MadeInside.class, "inAMap", map, call)));
    }

    @Test
    void norOneMadeInAListsReplaceAll() {
        assertEquals(Set.of("0", "2"), found(Scenario.of(MadeInside.class, "inAListsReplaceAll")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"addAll", "putAll", "toConcurrentMap"})
    void norOneThatTheProgramsOwnCollectionMakesAsItIsAskedForIt(String call) {
        assertEquals(Set.of("none", "2"), found(Scenario.of(MadeInside.class, "asAskedFor", call)));
    }

    /** No model may show the field unwritten: publishing it is the map's promise. */
    @ParameterizedTest
    @EnumSource(MemoryModel.class)
    void aFieldWrittenThereIsSeen(MemoryModel model) {
        Scenario s = Scenario.of(MadeInside.class, "field").memoryModel(model);
        assertEquals(Set.of("none", "1"), s.search().bound(1).run().outcomes().keySet());
    }

    /** What comes after the function is another step if the function took one: here the second map is first to show. */
    @Test
    void anotherThreadMayComeBetweenTheFunctionAndItsMap() {
        assertEquals(
                Set.of("null null", "1 null", "1 1", "null 1"), found(Scenario.of(MadeInside.class, "twoMaps")));
    }

    /** What isn't ordered is still reported: a change once it is in the map, and a map that isn't thread-safe. */
    @Test
    void aRaceIsStillReported() {
        for (Scenario s : new Scenario[] {
            Scenario.of(MadeInside.class, "addedAfter"),
            Scenario.of(MadeInside.class, "inAMap", "not thread-safe", "computeIfAbsent")
        }) {
            assertTrue(
                    s.search().bound(1).run().outcomes().keySet().stream().anyMatch(o -> o.contains("CONCURRENT_USE")));
        }
    }
}

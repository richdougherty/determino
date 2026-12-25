package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.memory.ArrayCalls;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Elements read and written by {@code clone}, {@code Arrays} and the like behave as they do by plain loads and stores. */
class ArrayCallsTest {
    private static Set<String> outcomes(String program, MemoryModel model, int bound) {
        return new TreeSet<>(Scenario.of(ArrayCalls.class, program)
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(model)
                .explore(bound)
                .outcomes()
                .keySet());
    }

    /** What the JDK's code wrote brought nothing of its caller's along: a reader saw it, and then older values (1 0). */
    @ParameterizedTest
    @Tag("reproducer")
    @EnumSource(MemoryModel.class)
    void whatACallWritesComesAfterTheFenceBeforeIt(MemoryModel model) {
        for (String program : new String[] {
            "handedOverByAStore",
            "handedOverByFill",
            "handedOverByALongFill",
            "handedOverByABuffer",
            "handedOverByASort",
            "handedOverByToArray"
        }) {
            assertEquals(Set.of("0 0", "0 1", "1 1"), outcomes(program, model, 2), program);
        }
    }

    /** Without the fence, or with a plain load of the element, the older value may be read after it. */
    @Test
    void withoutTheFenceOrTheAcquiringLoadItDoesNot() {
        for (MemoryModel model : new MemoryModel[] {MemoryModel.ARM64, MemoryModel.JMM, MemoryModel.ARM32, MemoryModel.POWER}) {
            for (String program : new String[] {"filledWithNoFence", "filledAndReadPlainly"}) {
                assertTrue(outcomes(program, model, 2).contains("1 0"), program + " under " + model);
            }
        }
    }

    /** A call names all of an array, and writes some of it. */
    @ParameterizedTest
    @EnumSource(MemoryModel.class)
    void theElementsACallLeavesAloneAreAsBefore(MemoryModel model) {
        assertEquals(Set.of("0 1", "1 1"), outcomes("besideAnothersStore", model, 3));
        assertEquals(Set.of("0 0 1", "0 1 1", "1 1 1"), outcomes("filledByTwo", model, 2));
    }

    /** What a call's stores may go before is a choice of the model's: the reduced search tries it where the full one does. */
    @ParameterizedTest
    @EnumSource(
            value = MemoryModel.class,
            names = {"X86_64", "ARM64", "JMM", "POWER"})
    void theReducedSearchReachesTheSameOutcomes(MemoryModel model) {
        for (String program : new String[] {"handedOverByFill", "filledWithNoFence", "filledAndReadPlainly", "placedByFill", "besideAnothersStore"}) {
            assertEquals(
                    outcomes(program, model, 3, Reduction.NONE), outcomes(program, model, 3, Reduction.NEEDED_DEPARTURES), program);
        }
    }

    private static Set<String> outcomes(String program, MemoryModel model, int bound, Reduction reduction) {
        SearchResult result = Scenario.of(ArrayCalls.class, program)
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(model)
                .search()
                .bound(bound)
                .reduction(reduction)
                .maxRuns(200_000)
                .run();
        assertTrue(result.complete(), program);
        return new TreeSet<>(result.outcomes().keySet());
    }

    /** POWER put a store before one that it fences off from what {@code fill} wrote. */
    @Test
    @Tag("reproducer")
    void aStoreIsPlacedAfterWhatAFillFollows() {
        for (MemoryModel model : new MemoryModel[] {MemoryModel.POWER, MemoryModel.ARM32, MemoryModel.ARM64, MemoryModel.JMM}) {
            assertEquals(Set.of("1 2", "2 1", "2 2"), outcomes("placedByFill", model, 3), model.name());
        }
    }

    /** Under X86_64 an allocation between a store and a load sent the store to memory, as a fence does. */
    @Test
    @Tag("reproducer")
    void anAllocationIsNoFence() {
        storesAreBuffered("loadedAfterAnAllocation");
    }

    /** So did a thread's first use of a class that was initialised before. */
    @Test
    @Tag("reproducer")
    void usingAnInitialisedClassIsNoFence() {
        storesAreBuffered("loadedAfterUsingAClass");
    }

    private static void storesAreBuffered(String program) {
        for (MemoryModel model : MemoryModel.values()) {
            if (model != MemoryModel.SEQUENTIAL) {
                assertEquals(Set.of("0 0", "0 1", "1 0", "1 1"), outcomes(program, model, 3), program + " under " + model);
            }
        }
        assertEquals(Set.of("0 1", "1 0", "1 1"), outcomes(program, MemoryModel.SEQUENTIAL, 3));
    }
}

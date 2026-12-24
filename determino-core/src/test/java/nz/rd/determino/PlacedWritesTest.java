package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * A write that a weak model places before a later one in its location's coherence order: once the threads are
 * joined, the program's atomic read-modify-write must act on the value it reads, the coherence-last write. No schedule
 * may show a compare-and-set of the value just read failing, or an increment starting from another value.
 */
class PlacedWritesTest {
    private static Set<String> outcomes(String method, MemoryModel model) {
        SearchResult r = Scenario.of(examples.jmm.PlacedWrites.class, method).memoryModel(model)
                .explore(3, Reduction.NEEDED_DEPARTURES);
        Set<String> out = new TreeSet<>();
        r.schedules().forEach((label, schedule) -> out.add(label.strip()));
        return out;
    }

    @Test
    void aCompareAndSetOfTheValueJustReadHoldsAfterTheWritersAreJoined() {
        for (MemoryModel m : MemoryModel.values()) {
            assertEquals(Set.of("1 true", "2 true"), outcomes("casAfterLazySets", m), m.toString());
        }
    }

    @Test
    void anIncrementStartsFromTheValueJustRead() {
        for (MemoryModel m : MemoryModel.values()) {
            assertEquals(Set.of("1 1 2", "2 2 3"), outcomes("incrementAfterLazySets", m), m.toString());
        }
    }

    @Test
    void aFieldUpdatersCompareAndSetHoldsAfterTheWritersAreJoined() {
        for (MemoryModel m : MemoryModel.values()) {
            assertEquals(Set.of("1 true", "2 true"), outcomes("updaterCasAfterPlainWrites", m), m.toString());
        }
    }
}

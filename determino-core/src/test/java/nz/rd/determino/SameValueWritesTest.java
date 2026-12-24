package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.SameValueWrites;
import java.util.Set;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * An atomic update that writes the value already there is a write, and releases. It was taken for none, as a failed
 * compare-and-set is, so what came before it could go unseen (found by jcstress's RMW_09_GAS_Effects).
 */
class SameValueWritesTest {
    /** Whether a heap buffer's view has atomic access modes: on JDK 21. From JDK 25 the JDK throws, and so does the run. */
    private static final boolean HEAP_VIEW_ATOMICS = Runtime.version().feature() < 25;

    private static Set<String> outcomes(MemoryModel model, String method, Object... args) {
        return Scenario.of(SameValueWrites.class, method, args)
                .memoryModel(model)
                .explore(2, Reduction.NEEDED_DEPARTURES)
                .outcomes()
                .keySet();
    }

    @Tag("reproducer")
    @ParameterizedTest
    @ValueSource(strings = {"atomic", "atomicArray", "updater", "field", "exchange", "array", "heapView", "directView", "unsafe"})
    void anUpdateToTheSameValueReleases(String kind) {
        for (MemoryModel model : MemoryModel.values()) {
            if (model == MemoryModel.SEQUENTIAL) {
                continue;
            }
            Set<String> seen = outcomes(model, "publish", kind);
            if (kind.equals("heapView") && !HEAP_VIEW_ATOMICS) {
                assertTrue(!seen.isEmpty() && seen.stream().allMatch(o -> o.contains("Atomic access not supported for heap buffer")), model + ": " + seen);
                continue;
            }
            assertTrue(seen.contains("0 1") && !seen.contains("0 0"), model + ": " + seen);
        }
    }

    /** They count as different, since they are, and the program's own equals isn't called to find out. */
    @ParameterizedTest
    @EnumSource(MemoryModel.class)
    void swappingEqualObjectsReleases(MemoryModel model) {
        assertEquals(Set.of("old, equals called 0", "new 1, equals called 0"), outcomes(model, "equalObjects"));
    }
}

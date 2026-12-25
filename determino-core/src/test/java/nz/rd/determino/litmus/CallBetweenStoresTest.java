package nz.rd.determino.litmus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import nz.rd.determino.Edition;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.Scenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import rules.CallBetweenStores;

/** Calls into the JDK that C2 inlines to nothing, or to a look at the reference, order no stores under X86_64. */
class CallBetweenStoresTest {
    private static Set<Object> outcomes(String method) {
        var r = Scenario.of(CallBetweenStores.class, method)
                .edition(Edition.E2026_12_TYPICAL)
                .memoryModel(MemoryModel.X86_64)
                .search()
                .bound(3)
                .maxRuns(50_000)
                .run();
        assertTrue(r.complete(), method + ": " + r);
        return Set.copyOf(r.outcomes().keySet());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "noCall", "requireNonNull", "requireNonNullWithAMessage", "requireNonNullElse", "isNull", "nonNull",
        "integerEquals", "objectsEquals", "objectsHashCode"
    })
    void theStoresAroundItMaySwap(String method) {
        assertEquals(Set.of("true 1", "false 0", "false 1", "true 0"), outcomes(method));
    }

    @Test
    void anObjectPublishedThroughRequireNonNullMayBeFoundWithoutItsField() {
        assertEquals(Set.of("none", "8080", "0"), outcomes("published"));
    }

    @Test
    void aListsEqualsReadsWhatTheThreadStoredInItsArray() {
        assertEquals(Set.of("true false"), outcomes("equalViews"));
    }

    /**
     * C2's code kept the stores around the first two in 40 dumps of each (21, x86-64). It keeps them before an {@code Optional}
     * that is stored, as here, and may swap them round one that isn't: that isn't given, an accepted gap.
     */
    @ParameterizedTest
    @ValueSource(strings = {"stringEquals", "listOf", "optionalOf"})
    void theStoresAroundTheseKeepTheirOrder(String method) {
        assertEquals(Set.of("true 1", "false 0", "false 1"), outcomes(method));
    }
}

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
import rules.NewObjectOrder;

/** Which stores may pass one another around a {@code new} under X86_64, as C2 has it. */
class NewObjectOrderTest {
    private static Set<Object> outcomes(String method, MemoryModel model) {
        var r = Scenario.of(NewObjectOrder.class, method).edition(Edition.E2026_12_TYPICAL).memoryModel(model).search().bound(3).maxRuns(50_000).run();
        assertTrue(r.complete(), method + ": " + r);
        assertTrue(r.outcomes().containsKey("true 1") && r.outcomes().containsKey("false 0"), method + ": " + r);
        return Set.copyOf(r.outcomes().keySet());
    }

    @ParameterizedTest
    @ValueSource(strings = {"object", "box", "array", "inAStatic", "inAnArray", "byALocal", "oneOfTwo", "inWhatMayBeNew"})
    void aStoreBeforeANewObjectStaysBeforeTheStoreOfItsReference(String method) {
        assertEquals(Set.of("true 1", "false 0", "false 1"), outcomes(method, MemoryModel.X86_64));
    }

    /** C2's code turns these round: an object that never leaves its method isn't made at all. */
    @ParameterizedTest
    @ValueSource(strings = {"storeAfterTheNew", "objectThatStays"})
    void otherStoresMayStillSwap(String method) {
        assertTrue(outcomes(method, MemoryModel.X86_64).contains("true 0"));
    }

    /** Accepted: C2 keeps this order, but we look for the object's making and its store in one method only. Java allows it. */
    @Test
    void anObjectMadeByACallIsNotSeenToLeave() {
        assertTrue(outcomes("madeByACall", MemoryModel.X86_64).contains("true 0"));
    }

    /** Accepted until C2's code for ARM64 has been looked at. Java allows it. */
    @Test
    void onArm64TheStoreMayStillComeLater() {
        assertTrue(outcomes("object", MemoryModel.ARM64).contains("true 0"));
    }
}

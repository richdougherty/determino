package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import nz.rd.determino.Edition;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.Scenario;
import nz.rd.determino.internal.engine.SystemProperties;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Whether a forbidden outcome would be noticed if the model gave it. A search that doesn't find one shows little unless it
 * would have: so each row of a CPU's {@link Mapping} is taken out in turn, and the same search, no deeper, must then find the
 * outcome which that row is there to forbid.
 *
 * <p>Not here: ARM32's {@code monitorEnter}, and X86_64's monitors and volatile read-modify-writes. No litmus program tells a
 * model without them from a whole one: another rule orders the same (on x86 the store buffer is drained in a second place).
 */
class BrokenMappingTest {
    @ParameterizedTest
    @CsvSource({
        // model, row, class, program, outcome
        "ARM64, load.ACQUIRE, AcquireLoads, WRC_acquirePlain, 1 1 0",
        "ARM64, load.VOLATILE, AcquireLoads, WRC_volatilePlain, 1 1 0",
        "ARM64, store.RELEASE, Litmus, MP_releaseAcquire, 1 0",
        "ARM64, store.VOLATILE, Litmus, MP_volatile, 1 0",
        "ARM64, rmw.ACQUIRE, Litmus, MP_acquireRmw, 1 0",
        "ARM64, rmw.RELEASE, Litmus, MP_releaseRmw, 1 0",
        "ARM64, rmw.VOLATILE, OneRow, volatileRmw, 1 0",
        "ARM64, fence.FULL, Litmus, R_fences, 2 0",
        "ARM64, fence.ACQUIRE, Litmus, MP_fences, 1 0",
        "ARM64, fence.RELEASE, Litmus, MP_fences, 1 0",
        "ARM64, fence.LOAD_LOAD, Litmus, MP_storeStoreLoadLoad, 1 0",
        "ARM64, fence.STORE_STORE, Litmus, MP_storeStoreLoadLoad, 1 0",
        "ARM64, constructorEnd, OneRow, finalField, 0",
        "ARM32, load.ACQUIRE, AcquireLoads, WRC_acquirePlain, 1 1 0",
        "ARM32, load.VOLATILE, AcquireLoads, WRC_volatilePlain, 1 1 0",
        "ARM32, store.RELEASE, Litmus, MP_releaseAcquire, 1 0",
        "ARM32, store.VOLATILE, Litmus, MP_volatile, 1 0",
        "ARM32, rmw.ACQUIRE, Litmus, MP_acquireRmw, 1 0",
        "ARM32, rmw.RELEASE, Litmus, MP_releaseRmw, 1 0",
        "ARM32, rmw.VOLATILE, OneRow, volatileRmw, 1 0",
        "ARM32, fence.FULL, Litmus, ISA2_data, 1 1 0",
        "ARM32, fence.ACQUIRE, Litmus, MP_fences, 1 0",
        "ARM32, fence.RELEASE, Litmus, MP_fences, 1 0",
        "ARM32, fence.LOAD_LOAD, Litmus, MP_storeStoreLoadLoad, 1 0",
        "ARM32, fence.STORE_STORE, Litmus, MP_storeStoreLoadLoad, 1 0",
        "ARM32, constructorEnd, OneRow, finalField, 0",
        "ARM32, monitorExit, Litmus, SB_unlock, 0 0",
        "POWER, load.ACQUIRE, Litmus, MP_releaseAcquire, 1 0",
        "POWER, load.VOLATILE, Litmus, MP_volatile, 1 0",
        "POWER, store.RELEASE, Litmus, MP_releaseAcquire, 1 0",
        "POWER, store.VOLATILE, Litmus, MP_volatile, 1 0",
        "POWER, rmw.ACQUIRE, Litmus, MP_acquireRmw, 1 0",
        "POWER, rmw.RELEASE, Litmus, MP_releaseRmw, 1 0",
        "POWER, rmw.VOLATILE, OneRow, volatileRmw, 1 0",
        "POWER, fence.FULL, Litmus, ISA2_data, 1 1 0",
        "POWER, fence.ACQUIRE, Litmus, MP_fences, 1 0",
        "POWER, fence.RELEASE, Litmus, MP_fences, 1 0",
        "POWER, fence.LOAD_LOAD, Litmus, MP_storeStoreLoadLoad, 1 0",
        "POWER, fence.STORE_STORE, Litmus, MP_storeStoreLoadLoad, 1 0",
        "POWER, constructorEnd, Litmus, MP_volatileConstructor, 0",
        "POWER, monitorExit, Litmus, MP_lockedWriterCallBetween, 1 0",
        "X86_64, store.VOLATILE, Litmus, SB_volatile, 0 0",
        "X86_64, rmw.PLAIN, Litmus, MP_plainRmw, 1 0",
        "X86_64, fence.FULL, Litmus, R_fences, 2 0",
    })
    void aRowTakenOutIsNoticedWithinTheSameBound(MemoryModel model, String row, String type, String program, String outcome)
            throws Exception {
        // LitmusTest's bounds, but for a constructor's end: ARM64 without it gives 0 at three departures, not at two.
        int bound = model == MemoryModel.X86_64 || row.equals("constructorEnd") ? 3 : 2;
        SearchResult healthy = search(model, type, program, bound);
        assertTrue(healthy.complete(), healthy.toString());
        assertFalse(healthy.outcomes().containsKey(outcome), model + " gives " + outcome);
        SearchResult broken = without(row, () -> search(model, type, program, bound));
        assertTrue(broken.outcomes().containsKey(outcome), model + " without " + row + " goes unnoticed: " + broken.outcomes().keySet());
    }

    @Test
    void aRowThatDoesNotExistIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> without("fence.FULLL", () -> Mapping.hotSpot(MemoryModel.ARM64)));
        assertEquals(Mapping.HOTSPOT_AARCH64, Mapping.hotSpot(MemoryModel.ARM64));
    }

    private static SearchResult search(MemoryModel model, String type, String program, int bound) throws ClassNotFoundException {
        return Scenario.of(Class.forName("examples.litmus." + type), program)
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(model)
                .search()
                .bound(bound)
                .run();
    }

    private interface Body<T> {
        T run() throws Exception;
    }

    private static <T> T without(String rows, Body<T> body) throws Exception {
        System.setProperty(SystemProperties.INTERNAL_BROKEN_MAPPING, rows);
        try {
            return body.run();
        } finally {
            System.clearProperty(SystemProperties.INTERNAL_BROKEN_MAPPING);
        }
    }
}

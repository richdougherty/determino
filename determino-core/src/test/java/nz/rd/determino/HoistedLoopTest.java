package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jmm.ProgressLoop;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Which stores in a loop keep a compiler from reading a plain stop flag once and for all. */
class HoistedLoopTest {
    /** The worker goes round a few times, the flag is set, and the worker's next read of it keeps the old value if it may. */
    private static String label(String method, MemoryModel model) {
        Script script = new Script()
                .runUntil("main", Script.on("ProgressLoop.stop"))
                .runUntil("t.0", Script.on("ProgressLoop.stop"), 4)
                .runUntilBlocked("main")
                .choose("t.0", Script.on("ProgressLoop.stop"), "keeps false");
        return Scenario.of(ProgressLoop.class, method)
                .edition(Edition.E2026_12_TYPICAL)
                .memoryModel(model)
                .stepLimit(2_000)
                .run(script)
                .label()
                .strip();
    }

    /** As on HotSpot, where each of these loops ends and only the one with a plain store may hang. */
    @ParameterizedTest
    @EnumSource(
            value = MemoryModel.class,
            names = {"JMM", "ARM64", "X86_64"})
    @Tag("reproducer")
    void aLoopThatStoresMoreThanPlainlyReadsItsFlagAgain(MemoryModel model) {
        for (String loop : new String[] {"run", "release", "opaque", "atomic", "atomicAdd"}) {
            assertEquals("ended", label(loop, model), loop);
        }
        assertTrue(label("plainCounter", model).startsWith("STEP_LIMIT"));
    }
}

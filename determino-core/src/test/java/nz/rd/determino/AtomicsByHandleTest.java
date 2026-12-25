package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.memory.AtomicsByHandle;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** An atomic's method called through a method handle or {@code Method.invoke} is the operation that a call of it is. */
class AtomicsByHandleTest {
    private static Set<String> outcomes(String method, String how, boolean writes, MemoryModel model) {
        SearchResult r =
                Scenario.of(AtomicsByHandle.class, method, how, writes).memoryModel(model).explore(2);
        assertTrue(r.complete(), r.toString());
        return r.outcomes().keySet();
    }

    /** It was a false CONCURRENT_USE of the list, by default settings. */
    @ParameterizedTest
    @ValueSource(strings = {"handle", "reflection", "array", "updater", "function"})
    void aListHandedOverIsNoConcurrentUse(String how) {
        for (boolean writes : new boolean[] {true, false}) {
            assertEquals(
                    Set.of("-", "[7]"),
                    outcomes("listHandedOver", how, writes, MemoryModel.X86_64),
                    writes ? "written so" : "read so");
        }
    }

    /** Under ARM64 and the JMM "1 0" was found: told, and what was written before not seen. */
    @ParameterizedTest
    @ValueSource(strings = {"handle", "reflection", "array", "updater", "function"})
    void whatWasWrittenBeforeIsSeen(String how) {
        for (MemoryModel model : new MemoryModel[] {MemoryModel.ARM64, MemoryModel.JMM}) {
            for (boolean writes : new boolean[] {true, false}) {
                assertEquals(
                        Set.of("0 0", "0 1", "1 1"),
                        outcomes("message", how, writes, model),
                        model + (writes ? ", written so" : ", read so"));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(MemoryModel.class)
    void theyGiveAndThrowWhatTheJvmsDo(MemoryModel model) throws Throwable {
        String real = AtomicsByHandle.results();
        for (Edition edition : new Edition[] {Edition.E2026_12_TYPICAL, Edition.E2026_12_MAXIMAL}) {
            assertEquals(
                    real,
                    Scenario.of(AtomicsByHandle.class, "results")
                            .edition(edition)
                            .memoryModel(model)
                            .run(Oracle.usual())
                            .label(),
                    edition.toString());
        }
    }
}

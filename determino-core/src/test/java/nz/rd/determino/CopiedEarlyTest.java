package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.litmus.CopiedEarly;
import java.util.Set;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** A value read before it is written can't be the reason that it is written, however it is copied on the way. */
class CopiedEarlyTest {
    @ParameterizedTest
    @CsvSource({
        "throughAField, X86_64", "throughAField, ARM64", "throughAField, JMM", "throughAField, ARM32", "throughAField, POWER",
        "fromASecondRead, X86_64", "fromASecondRead, ARM64", "fromASecondRead, JMM", "fromASecondRead, ARM32",
        "fromASecondRead, POWER", "throughTwoFields, X86_64", "throughTwoFields, ARM64", "throughTwoFields, JMM",
        "throughTwoFields, ARM32", "throughTwoFields, POWER"
    })
    void noValueComesOutOfNothing(String method, MemoryModel model) {
        assertEquals(Set.of("0 0"), outcomes(method, model));
    }

    /** A store that takes nothing from the read still goes first. */
    @ParameterizedTest
    @EnumSource(names = {"X86_64", "ARM64", "JMM", "ARM32", "POWER"})
    void aStoreOfItsOwnIsSeenEarly(MemoryModel model) {
        assertTrue(outcomes("notCopied", model).contains("1 1"));
    }

    private static Set<String> outcomes(String method, MemoryModel model) {
        SearchResult r = Scenario.of(CopiedEarly.class, method)
                .edition(Edition.E2026_12_TYPICAL)
                .memoryModel(model)
                .explore(3, Reduction.NEEDED_DEPARTURES);
        assertTrue(r.complete(), r::toString);
        return r.outcomes().keySet();
    }
}

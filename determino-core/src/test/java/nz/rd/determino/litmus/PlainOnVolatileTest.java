package nz.rd.determino.litmus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.x86.PlainOnVolatile;
import java.util.Set;
import nz.rd.determino.Edition;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.Scenario;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** A {@code VarHandle}'s plain access of a field declared volatile is a plain one: C2 moves it (seen on HotSpot 21). */
class PlainOnVolatileTest {
    @Test
    @Tag("reproducer")
    void aPlainReadOfAVolatileFieldMayComeAfterALaterRead() {
        assertEquals(Set.of("0 0", "0 1", "1 0", "1 1"), outcomes("plainRead", Edition.E2026_12_TYPICAL));
    }

    @Test
    @Tag("reproducer")
    void aPlainWriteOfAVolatileFieldMayComeBeforeAnEarlierWrite() {
        assertEquals(Set.of("0 0", "0 1", "1 0", "1 1"), outcomes("plainWrite", Edition.E2026_12_TYPICAL));
    }

    /** The same search of the same shape, with volatile accesses; and x86 alone moves neither. */
    @Test
    void theFieldsOwnAccessesDont() {
        Set<String> ordered = Set.of("0 0", "0 1", "1 1");
        assertEquals(ordered, outcomes("volatileBoth", Edition.E2026_12_TYPICAL));
        assertEquals(ordered, outcomes("plainRead", Edition.E2026_12_MINIMAL));
        assertEquals(ordered, outcomes("plainWrite", Edition.E2026_12_MINIMAL));
    }

    @Test
    void readsOfOneFieldKeepTheirOrder() {
        assertEquals(Set.of("in order"), outcomes("oneField", Edition.E2026_12_TYPICAL));
        assertEquals(Set.of("1 2 3"), outcomes("ownWrites", Edition.E2026_12_TYPICAL));
    }

    /** C2 makes one load of two reads of one field, or keeps their order, whether an instruction or a handle makes them. */
    @Test
    @Tag("reproducer")
    void aHandlesReadAndAnInstructionsKeepTheirOrder() {
        Set<String> ordered = Set.of("0 0", "0 1", "1 1");
        for (MemoryModel m : new MemoryModel[] {MemoryModel.X86_64, MemoryModel.ARM64, MemoryModel.JMM}) {
            assertEquals(ordered, outcomes("fieldThenHandle", Edition.E2026_12_TYPICAL, m), m.name());
            assertEquals(ordered, outcomes("handleThenField", Edition.E2026_12_TYPICAL, m), m.name());
        }
    }

    /** C2 reads the flag once, before the loop: on HotSpot 21 and 25 such a loop never ended. */
    @Test
    @Tag("reproducer")
    void aLoopOnAPlainReadOfAVolatileFieldMayNeverEnd() {
        for (MemoryModel m : new MemoryModel[] {MemoryModel.X86_64, MemoryModel.ARM64}) {
            assertTrue(spinsForever(m, true), m.name());
            assertFalse(spinsForever(m, false), m.name());
        }
    }

    private static boolean spinsForever(MemoryModel model, boolean plain) {
        return Scenario.of(PlainOnVolatile.class, "spin", plain)
                .edition(Edition.E2026_12_TYPICAL)
                .memoryModel(model)
                .explore(2)
                .outcomes()
                .keySet()
                .stream()
                .anyMatch(o -> o.contains("STEP_LIMIT"));
    }

    /** Within four departures; a volatile flag's lost order, taken for a plain one's, shows within three. */
    private static Set<String> outcomes(String program, Edition edition) {
        return outcomes(program, edition, MemoryModel.X86_64, 4);
    }

    /** Every run: more departures than there are steps. */
    private static Set<String> outcomes(String program, Edition edition, MemoryModel model) {
        return outcomes(program, edition, model, 1_000);
    }

    private static Set<String> outcomes(String program, Edition edition, MemoryModel model, int bound) {
        SearchResult r = Scenario.of(PlainOnVolatile.class, program)
                .edition(edition)
                .memoryModel(model)
                .search()
                .bound(bound)
                .reduction(Reduction.NEEDED_DEPARTURES)
                .run();
        assertTrue(r.complete(), r.toString());
        return r.outcomes().keySet();
    }
}

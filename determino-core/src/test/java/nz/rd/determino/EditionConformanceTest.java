package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import examples.litmus.Litmus;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * A snapshot of each {@link Edition} constant, written out by hand from the tables in {@code Edition.java}: a dated
 * constant never changes meaning, so a later change to the code that alters one fails here. For each constant and each
 * {@link MemoryModel}: the table's row ({@link Edition#options}), the on/off options a scenario under both actually has
 * on, and whether dependency ordering (a setting per scope, not on/off) is on for the program's classes; then each
 * constant's default model, budgets and text, and the names {@link Edition#named} takes.
 *
 * <p>The options on in a scenario are the table's on/off ones, and {@code shutdownHooks} and {@code spinHeuristic}, which
 * are on unless turned off whatever the edition ({@link Option}). A new constant gets its own rows here.
 */
class EditionConformanceTest {
    /**
     * One line per constant and model: {@code text MODEL | the table's row | the on/off options on | dependency ordering}.
     * Option names in the table's order ({@link Option}'s).
     */
    private static final String EXPECTED = """
            2026-12-minimal SEQUENTIAL | - | shutdownHooks spinHeuristic | false
            2026-12-minimal X86_64 | - | shutdownHooks spinHeuristic | false
            2026-12-minimal ARM64 | - | shutdownHooks spinHeuristic | false
            2026-12-minimal JMM | - | shutdownHooks spinHeuristic | false
            2026-12-minimal ARM32 | - | shutdownHooks spinHeuristic | false
            2026-12-minimal POWER | - | shutdownHooks spinHeuristic | false
            2026-12-typical SEQUENTIAL | hoistedReads unalignedTearing spuriousCasFailures spuriousWakeups busyTime \
            | hoistedReads unalignedTearing spuriousCasFailures shutdownHooks spuriousWakeups busyTime spinHeuristic | false
            2026-12-typical X86_64 | loadBuffering compilerReorderings hoistedReads storeScheduling loadScheduling lockElision lockCoarsening \
            unalignedTearing spuriousWakeups busyTime | loadBuffering compilerReorderings hoistedReads storeScheduling loadScheduling lockElision \
            lockCoarsening unalignedTearing shutdownHooks spuriousWakeups busyTime spinHeuristic | false
            2026-12-typical ARM64 | loadBuffering compilerReorderings hoistedReads loadScheduling lockElision lockCoarsening unalignedTearing \
            spuriousCasFailures spuriousWakeups busyTime | loadBuffering compilerReorderings hoistedReads loadScheduling lockElision lockCoarsening \
            unalignedTearing spuriousCasFailures shutdownHooks spuriousWakeups busyTime spinHeuristic | false
            2026-12-typical JMM | loadBuffering compilerReorderings hoistedReads lockElision lockCoarsening unalignedTearing spuriousCasFailures \
            dependencyOrdering spuriousWakeups busyTime | loadBuffering compilerReorderings hoistedReads lockElision lockCoarsening unalignedTearing \
            spuriousCasFailures shutdownHooks spuriousWakeups busyTime spinHeuristic | true
            2026-12-typical ARM32 | loadBuffering compilerReorderings hoistedReads lockElision lockCoarsening unalignedTearing spuriousCasFailures \
            spuriousWakeups busyTime | loadBuffering compilerReorderings hoistedReads lockElision lockCoarsening unalignedTearing spuriousCasFailures \
            shutdownHooks spuriousWakeups busyTime spinHeuristic | false
            2026-12-typical POWER | loadBuffering compilerReorderings hoistedReads lockElision lockCoarsening \
            unalignedTearing spuriousCasFailures spuriousWakeups busyTime | loadBuffering compilerReorderings \
            hoistedReads lockElision lockCoarsening unalignedTearing spuriousCasFailures shutdownHooks \
            spuriousWakeups busyTime spinHeuristic | false
            2026-12-maximal SEQUENTIAL | hoistedReads wordTearing unalignedTearing spuriousCasFailures \
            spuriousWakeups directorySync preciseGc shortLivedLocals busyTime | hoistedReads wordTearing unalignedTearing spuriousCasFailures \
            shutdownHooks spuriousWakeups directorySync preciseGc shortLivedLocals busyTime \
            spinHeuristic | false
            2026-12-maximal X86_64 | loadBuffering compilerReorderings hoistedReads storeScheduling loadScheduling lockElision lockCoarsening \
            unalignedTearing spuriousWakeups directorySync preciseGc shortLivedLocals busyTime \
            | loadBuffering compilerReorderings hoistedReads storeScheduling loadScheduling lockElision lockCoarsening unalignedTearing \
            shutdownHooks spuriousWakeups directorySync preciseGc shortLivedLocals busyTime spinHeuristic | false
            2026-12-maximal ARM64 | loadBuffering compilerReorderings hoistedReads loadScheduling lockElision lockCoarsening unalignedTearing \
            spuriousCasFailures spuriousWakeups directorySync preciseGc shortLivedLocals busyTime \
            | loadBuffering compilerReorderings hoistedReads loadScheduling lockElision lockCoarsening unalignedTearing spuriousCasFailures \
            shutdownHooks spuriousWakeups directorySync preciseGc shortLivedLocals busyTime \
            spinHeuristic | false
            2026-12-maximal JMM | loadBuffering compilerReorderings hoistedReads lockElision lockCoarsening wordTearing unalignedTearing \
            spuriousCasFailures dependencyOrdering spuriousWakeups directorySync preciseGc \
            shortLivedLocals busyTime | loadBuffering compilerReorderings hoistedReads lockElision lockCoarsening wordTearing unalignedTearing \
            spuriousCasFailures shutdownHooks spuriousWakeups directorySync preciseGc \
            shortLivedLocals busyTime spinHeuristic | true
            2026-12-maximal ARM32 | loadBuffering compilerReorderings hoistedReads lockElision lockCoarsening wordTearing unalignedTearing \
            spuriousCasFailures spuriousWakeups directorySync preciseGc shortLivedLocals busyTime \
            | loadBuffering compilerReorderings hoistedReads lockElision lockCoarsening wordTearing unalignedTearing spuriousCasFailures \
            shutdownHooks spuriousWakeups directorySync preciseGc shortLivedLocals busyTime \
            spinHeuristic | false
            2026-12-maximal POWER | loadBuffering compilerReorderings hoistedReads lockElision lockCoarsening \
            unalignedTearing spuriousCasFailures spuriousWakeups directorySync preciseGc shortLivedLocals \
            busyTime | loadBuffering compilerReorderings hoistedReads lockElision lockCoarsening \
            unalignedTearing spuriousCasFailures shutdownHooks spuriousWakeups directorySync preciseGc \
            shortLivedLocals busyTime spinHeuristic | false
            """;

    private static String names(java.util.Collection<? extends Option<?>> options) {
        return options.isEmpty() ? "-" : options.stream().map(Option::text).collect(Collectors.joining(" "));
    }

    @Test
    void eachConstantsOptionsUnderEachModel() {
        List<String> lines = new ArrayList<>();
        for (Edition a : Edition.values()) {
            for (MemoryModel m : MemoryModel.values()) {
                Scenario s = Scenario.of(Litmus.class, "MP").edition(a).memoryModel(m);
                List<Option<?>> on = new ArrayList<>();
                for (Option<?> w : Option.values()) {
                    if (w.onOff() && w.on(s.program, s.settings)) {
                        on.add(w);
                    }
                }
                lines.add(a.text() + " " + m + " | " + names(a.options(m)) + " | " + names(on) + " | "
                        + Option.DEPENDENCY_ORDERING.on(s.program, s.settings));
                s.check(); // Never refused.
            }
        }
        assertEquals(EXPECTED, String.join("\n", lines) + "\n");
    }

    @Test
    void eachConstantsDefaultModelBudgetsAndText() {
        assertEquals("2026-12-minimal SEQUENTIAL 32 4 256; 2026-12-typical X86_64 32 4 256; 2026-12-maximal ARM32 32 4 256",
                java.util.Arrays.stream(Edition.values()).map(a -> a.text() + " " + a.defaultModel() + " " + a.historyDepth() + " "
                        + a.loopDepthLimit() + " " + a.loopCarriedLimit()).collect(Collectors.joining("; ")));
        assertEquals(List.of("E2026_12_MINIMAL", "E2026_12_TYPICAL", "E2026_12_MAXIMAL"),
                java.util.Arrays.stream(Edition.values()).map(Enum::name).toList());
        assertEquals(Edition.E2026_12_TYPICAL, Edition.LATEST);
        // A scenario's budgets are the constant's, unless given.
        for (Edition a : Edition.values()) {
            Scenario s = Scenario.of(Litmus.class, "MP").edition(a);
            assertEquals(a.historyDepth(), s.settings.historyDepth(), a.text());
            assertEquals(a.loopDepthLimit(), s.settings.loops().depth(), a.text());
            assertEquals(a.loopCarriedLimit(), s.settings.loops().carried(), a.text());
        }
    }

    /** With no model given (and none from the build), a scenario runs under its edition's default model. */
    @Test
    void theDefaultModelIsUsedWhenNoneIsGiven() {
        String before = System.getProperty(MemoryModel.PROPERTY);
        try {
            System.clearProperty(MemoryModel.PROPERTY);
            for (Edition a : Edition.values()) {
                assertEquals(a.defaultModel(), Scenario.of(Litmus.class, "MP").edition(a).settings.memoryModel, a.text());
                // Given, the model stays, whatever edition comes after.
                assertEquals(MemoryModel.JMM, Scenario.of(Litmus.class, "MP").memoryModel(MemoryModel.JMM).edition(a).settings.memoryModel, a.text());
            }
        } finally {
            if (before != null) {
                System.setProperty(MemoryModel.PROPERTY, before);
            }
        }
    }

    @Test
    void namedByTextEnumNameAnyCaseOrLatest() {
        for (Edition a : Edition.values()) {
            assertEquals(a, Edition.named(a.text()));
            assertEquals(a, Edition.named(a.name()));
            assertEquals(a, Edition.named(a.text().toUpperCase(java.util.Locale.ROOT)));
            assertEquals(a, Edition.named(a.name().toLowerCase(java.util.Locale.ROOT)));
            assertEquals(a, Edition.named(" " + a.text() + " "));
        }
        assertEquals(List.of("2026-12-minimal", "2026-12-typical", "2026-12-maximal"),
                java.util.Arrays.stream(Edition.values()).map(Edition::text).toList());
        assertEquals(Edition.E2026_12_MINIMAL, Edition.named("2026-12-minimal"));
        assertEquals(Edition.E2026_12_TYPICAL, Edition.named("2026-12-typical"));
        assertEquals(Edition.E2026_12_MAXIMAL, Edition.named("2026-12-maximal"));
        assertEquals(Edition.E2026_12_TYPICAL, Edition.named("latest"));
        assertEquals(Edition.E2026_12_TYPICAL, Edition.named("LATEST"));
        assertEquals("no edition 2026-12: latest, 2026-12-minimal, 2026-12-typical, 2026-12-maximal",
                assertThrows(IllegalArgumentException.class, () -> Edition.named("2026-12")).getMessage());
    }
}

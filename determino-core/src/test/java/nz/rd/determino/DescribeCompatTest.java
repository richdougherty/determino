package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.litmus.Litmus;
import java.util.List;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Schedule;
import org.junit.jupiter.api.Test;

/**
 * A schedule recorded under an older describe() line replays here without an options mismatch when the line says the
 * same rules ({@link Option#describedRules}, {@link Sandbox#optionsMismatch}): the call form of describe() before the
 * one grammar ({@code loadBuffering(false)}, {@code treat(scope=PRESET)}, {@code name(s1,s2=false)}), and the tokens of
 * methods and properties that are rules now. The old lines are as DescribeTest, CliTest and EditionOptionsTest had them.
 */
class DescribeCompatTest {
    private static Scenario mp() {
        return Scenario.of(Litmus.class, "MP").edition(Edition.E2026_12_TYPICAL);
    }

    private static void same(String recorded, Scenario now) {
        assertEquals(Option.describedRules(recorded), Option.describedRules(now.describe()), recorded + " | " + now.describe());
    }

    @Test
    void todaysLinesInTheCallForm() {
        same("ARM64 2026-12-typical loadBuffering(false)", mp().memoryModel(MemoryModel.ARM64).loadBuffering(false));
        same("SEQUENTIAL 2026-12-typical processors(4) stepLimit(200) timeLimit(PT0.5S)",
                Option.with(Option.with(Option.with(mp(), "processors=4"), "stepLimit=200"), "timeLimit=PT0.5S"));
        same("SEQUENTIAL 2026-12-typical treat(java.util.concurrent.*=UNDER_TEST)",
                mp().treat(Treatment.UNDER_TEST, "java.util.concurrent.*"));
        same("SEQUENTIAL 2026-12-typical concurrentUse(examples.Foo=EXPLORED)",
                mp().with(Option.CONCURRENT_USE, "examples.Foo", Treatment.ConcurrentUse.EXPLORED));
        same("JMM 2026-12-minimal memoryModel(examples.lib.*=SEQUENTIAL) historyDepth(40)"
                        + " dependencyOrdering(org.jctools.**,java.util.concurrent.*=false)",
                Scenario.of(Litmus.class, "MP").edition(Edition.E2026_12_MINIMAL).memoryModel(MemoryModel.JMM)
                        .memoryModel("examples.lib.*", MemoryModel.SEQUENTIAL).historyDepth(40)
                        .dependencyOrdering("org.jctools.**").with(Option.DEPENDENCY_ORDERING, "java.util.concurrent.*", false));
        same("SEQUENTIAL 2026-12-typical faults(0.5,OUT_OF_MEMORY)",
                Option.with(mp(), "faults=0.5,OUT_OF_MEMORY"));
    }

    @Test
    void theTokensOfMethodsThatAreRulesNow() {
        same("SEQUENTIAL 2026-12-typical jdkConcurrency", mp().treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY));
        same("SEQUENTIAL 2026-12-typical racyJdkCollections", mp().treat(Treatment.UNDER_TEST, JdkGroups.RACY_COLLECTIONS));
        same("SEQUENTIAL 2026-12-typical racyJdkText", mp().treat(Treatment.UNDER_TEST, JdkGroups.RACY_TEXT));
        same("SEQUENTIAL 2026-12-typical jdkClasses(java.util.HashMap,java.util.TreeMap)",
                mp().treat(Treatment.UNDER_TEST, "java.util.HashMap", "java.util.TreeMap"));
        same("X86_64 2026-12-typical sequentiallyConsistent(examples.lib.*)",
                mp().memoryModel(MemoryModel.X86_64).memoryModel("examples.lib.*", MemoryModel.SEQUENTIAL));
        same("X86_64 2026-12-typical sequentiallyConsistent", mp().memoryModel(MemoryModel.X86_64).memoryModel("**", MemoryModel.SEQUENTIAL));
        same("SEQUENTIAL 2026-12-typical unmodelledArrays(examples.lib.Checksum)", mp().unsteppedArrays("examples.lib.Checksum"));
        same("SEQUENTIAL 2026-12-typical -Ddetermino.checkConfinedUse=false",
                mp().with(Option.CONCURRENT_USE, "**", Treatment.ConcurrentUse.EXPLORED));
        same("SEQUENTIAL 2026-12-typical gc(0.0) preciseGc", mp().preciseGc());
        same("SEQUENTIAL 2026-12-typical gc(0.0) preciseGc shortLivedLocals", mp().shortLivedLocals());
    }

    @Test
    void aSettingThisReleaseDoesntHaveStillDiffers() {
        assertNotEquals(
                Option.describedRules("SEQUENTIAL 2026-12-typical -Ddetermino.jdkInside=none"),
                Option.describedRules(mp().describe()));
        assertNotEquals(
                Option.describedRules("SEQUENTIAL 2026-12-typical loadBuffering(false)"),
                Option.describedRules("SEQUENTIAL 2026-12-typical loadBuffering"));
    }

    /** End to end: a schedule whose header has the old form replays with no mismatch reported; another form, the same. */
    @Test
    void aScheduleRecordedInTheOldFormReplaysWithoutAMismatch() {
        Scenario tso = mp().memoryModel(MemoryModel.X86_64).processors(4);
        Schedule weak = tso.explore(2, Reduction.NEEDED_DEPARTURES).schedules().get("0 0");
        assertEquals("X86_64 2026-12-typical processors=4", weak.options());
        Schedule old = weak.options("X86_64 2026-12-typical processors(4)");
        assertNull(tso.optionsMismatch(old));
        assertEquals("0 0", tso.replay(old).label());
        assertTrue(tso.processors(2).optionsMismatch(old).startsWith("the schedule was recorded under other options"));
        for (String other : List.of("X86_64 2026-12-typical processors(4) loadBuffering(false)")) {
            assertTrue(tso.optionsMismatch(weak.options(other)) != null, other);
        }
    }
}

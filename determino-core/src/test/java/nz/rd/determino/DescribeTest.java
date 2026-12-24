package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.litmus.Litmus;
import examples.spin.RuleSpins;
import java.time.Duration;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Schedule;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/** {@link Sandbox#describe()}: the options a run is made under, in its schedule, its stall report, and checked on replay. */
class DescribeTest {
    private static Scenario sb() {
        return Scenario.of(Litmus.class, "SB");
    }

    /** A cluster's partitions are said as the option takes them by name: one token, durations in ms. */
    @Test
    void networkPartitionsAreSaidAsTheyAreNamed() {
        Cluster c = Cluster.of(examples.nodes.Counter.class).networkPartitions(0.1, Duration.ofMillis(100), Duration.ofMillis(200));
        assertTrue(c.describe().contains(" networkPartitions=0.1,100ms,200ms"), c.describe());
        assertEquals(c.describe(), Option.with(Cluster.of(examples.nodes.Counter.class), "networkPartitions=0.1,100ms,200ms").describe());
    }

    @Test
    void theDefaultsAndThePresetsSayOnlyWhatDiffers() {
        assertEquals("SEQUENTIAL 2026-12-typical", sb().describe());
        // What were the presets HOTSPOT_X86 and HOTSPOT_ARM: the CPU with the compiler layer and load buffering.
        assertEquals("X86_64 2026-12-typical", ModelSetup.typical(MemoryModel.X86_64).apply(sb()).describe());
        assertEquals("ARM64 2026-12-typical loadBuffering=false", ModelSetup.typical(MemoryModel.ARM64).apply(sb()).loadBuffering(false).describe());
        // Under the default edition (2026-12-typical, from the build) the JMM has load buffering, so only what
        // differs is said; under 2026-12-minimal the model's own options are the base.
        assertEquals("JMM 2026-12-typical incoherentPlainReads", sb().memoryModel(MemoryModel.JMM).loadBuffering().incoherentPlainReads().describe());
        assertEquals("JMM 2026-12-minimal loadBuffering incoherentPlainReads",
                sb().memoryModel(MemoryModel.JMM).edition(Edition.E2026_12_MINIMAL).loadBuffering().incoherentPlainReads().describe());
        // A switch set as the model has it anyway says nothing; the compiler layer's parts off, each.
        assertEquals("X86_64 2026-12-typical", ModelSetup.typical(MemoryModel.X86_64).apply(sb()).loadBuffering(true).hoistedReads().describe());
        assertEquals("X86_64 2026-12-typical hoistedReads=false storeScheduling=false loadScheduling=false lockElision=false lockCoarsening=false",
                ModelSetup.typical(MemoryModel.X86_64).apply(sb()).lockCoarsening(false).lockElision(false).loadScheduling(false).storeScheduling(false)
                        .hoistedReads(false).describe());
        // 2026-12-typical turns X86_64's compiler layer on, so it isn't said; under 2026-12-minimal it is.
        assertEquals("X86_64 2026-12-typical hoistedReads=false", sb().memoryModel(MemoryModel.X86_64).compilerReorderings().hoistedReads(false).describe());
        assertEquals("X86_64 2026-12-minimal compilerReorderings hoistedReads=false",
                sb().memoryModel(MemoryModel.X86_64).edition(Edition.E2026_12_MINIMAL).compilerReorderings().hoistedReads(false).describe());
        assertEquals("SEQUENTIAL 2026-12-typical shutdownHooks=false spinHeuristic=false", sb().spinHeuristic(false).shutdownHooks(false).describe());
    }

    /** Under 2026-12-minimal, where spuriousCasFailures and spuriousWakeups aren't the default and so are said. */
    @Test
    void everyKindOfOptionInAFixedOrder() {
        String all = "ARM32 2026-12-minimal treat(java.util.concurrent.*)=UNDER_TEST treat(java.util.HashMap)=UNDER_TEST wordTearing"
                + " spuriousCasFailures processors=4 spuriousWakeups"
                + " gc=0.5 stepLimit=5000 timeLimit=PT1S spinHeuristic=false spinLoop=pkg.A#run[1] workingLoop=pkg.B#run[1] strictStalls";
        // Each one by name, as the front ends give them, says the same too.
        Scenario named = Option.treat(Option.treat(sb().memoryModel(MemoryModel.ARM32).edition(Edition.E2026_12_MINIMAL),
                "java.util.concurrent.*=UNDER_TEST"), "java.util.HashMap=UNDER_TEST");
        for (String o : java.util.List.of("wordTearing", "spuriousCasFailures", "processors=4",
                "spuriousWakeups", "gc=0.5", "stepLimit=5000", "timeLimit=1s", "spinHeuristic=false", "spinLoop=pkg.A#run[1]",
                "workingLoop=pkg.B#run[1]", "strictStalls")) {
            named = Option.with(named, o);
        }
        assertEquals(all, named.describe());
        assertEquals(all, sb().memoryModel(MemoryModel.ARM32).edition(Edition.E2026_12_MINIMAL).treat(Treatment.UNDER_TEST, "java.util.concurrent.*", "java.util.HashMap").wordTearing().spuriousCasFailures()
                .processors(4).spuriousWakeups().gc(0.5).stepLimit(5_000).timeLimit(Duration.ofSeconds(1)).spinHeuristic(false)
                .spinLoop("pkg.A#run[1]").workingLoop("pkg.B#run[1]").strictStalls().describe());
        // The same options in another order say the same; treatment rules keep theirs (of two as close, the later wins).
        assertEquals(all, sb().strictStalls().workingLoop("pkg.B#run[1]").spinLoop("pkg.A#run[1]").spinHeuristic(false).timeLimit(Duration.ofSeconds(1))
                .stepLimit(5_000).gc(0.5).edition(Edition.E2026_12_MINIMAL).spuriousWakeups().processors(4).treat(Treatment.UNDER_TEST, "java.util.concurrent.*").spuriousCasFailures().treat(Treatment.UNDER_TEST, "java.util.HashMap")
                .wordTearing().memoryModel(MemoryModel.ARM32).describe());
        // Recording and probes aren't options of the model.
        assertEquals("SEQUENTIAL 2026-12-typical", sb().probe("examples.litmus.Litmus#SB").notes(n -> {}).describe());
    }

    @Test
    void aSchedulesTextCarriesTheOptionsAndReadsBack() {
        Scenario s = sb().memoryModel(MemoryModel.X86_64);
        SearchResult r = s.explore(2, Reduction.NEEDED_DEPARTURES);
        Schedule weak = r.schedules().get("0 0");
        assertNotNull(weak, r.outcomes().keySet().toString());
        assertEquals(s.describe(), weak.options());
        String text = weak.text();
        assertTrue(text.startsWith("determino schedule 1\n# edition: 2026-12-typical\n# engine: " + Schedule.ENGINE + "\n# options: X86_64 2026-12-typical\n"),
                text);
        Schedule back = Schedule.parse(text);
        assertEquals(weak, back);
        assertEquals(text, back.text());
        assertNull(s.optionsMismatch(back));
        assertEquals("0 0", s.replay(back).label());
    }

    @Test
    void aScheduleWithoutOptionsStillReplays() {
        Scenario s = sb().memoryModel(MemoryModel.X86_64);
        Schedule weak = s.explore(2, Reduction.NEEDED_DEPARTURES).schedules().get("0 0");
        // As written before schedules recorded their options (and the edition and the engine).
        String old = weak.text().replaceAll("(?m)^# (options|anomalies|engine): .*\n", "");
        assertTrue(old.startsWith("determino schedule 1\n") && !old.contains("options"), old);
        Schedule parsed = Schedule.parse(old);
        assertNull(parsed.options());
        assertNull(s.optionsMismatch(parsed));
        Outcome o = s.replay(parsed);
        assertEquals("0 0", o.label());
        assertEquals(s.describe(), o.schedule().options()); // Replayed, it says what it ran under now.
    }

    @Test
    void aReplayUnderOtherOptionsSaysSo() {
        Scenario tso = sb().memoryModel(MemoryModel.X86_64);
        Schedule weak = tso.explore(2, Reduction.NEEDED_DEPARTURES).schedules().get("0 0");
        // Other options that the run doesn't depend on: it replays, and the mismatch is reported beside it.
        Scenario more = tso.processors(4);
        assertEquals("the schedule was recorded under other options: X86_64 2026-12-typical; replayed under: X86_64 2026-12-typical processors=4",
                more.optionsMismatch(weak));
        assertEquals("0 0", more.replay(weak).label());
        // Options it does depend on: the replay diverges, and its detail says both.
        Outcome sc = sb().replay(weak);
        assertEquals(Outcome.Kind.DIVERGED, sc.kind());
        assertTrue(sc.detail().endsWith("(the schedule was recorded under other options: X86_64 2026-12-typical; replayed under: SEQUENTIAL 2026-12-typical)"),
                sc.detail());
    }

    /**
     * What were the two system properties that changed outcomes are options or gone: the concurrent-use check off is
     * said as its rule, so a replay under the other setting says the options differ, as it does for any option.
     */
    @Test
    void whatWereOutcomePropertiesAreSaidAsRules() {
        Scenario tso = sb().memoryModel(MemoryModel.X86_64);
        Schedule weak = tso.explore(2, Reduction.NEEDED_DEPARTURES).schedules().get("0 0");
        assertEquals("X86_64 2026-12-typical", weak.options());
        Scenario other = sb().memoryModel(MemoryModel.X86_64).with(Option.CONCURRENT_USE, "**", Treatment.ConcurrentUse.EXPLORED);
        // The concurrent-use check, off, is an option now (it was -Ddetermino.checkConfinedUse=false), and java.util
        // is always inside (-Ddetermino.jdkInside=none is gone).
        String now = "X86_64 2026-12-typical concurrentUse(**)=EXPLORED";
        assertEquals(now, other.describe());
        assertEquals("the schedule was recorded under other options: X86_64 2026-12-typical; replayed under: " + now,
                other.optionsMismatch(weak));
    }

    @Test
    void aStallReportSaysTheOptions() {
        Scenario s = Scenario.of(RuleSpins.class, "run", "hashing").stepLimit(5_000).strictStalls();
        Outcome o = s.run(Oracle.usual());
        assertEquals(Outcome.Kind.STEP_LIMIT, o.kind());
        assertTrue(o.stall().contains("\nOptions: " + s.describe() + "\n"), o.stall());
        assertTrue(s.describe().contains("stepLimit=5000") && s.describe().endsWith("strictStalls"), s.describe());
    }
}

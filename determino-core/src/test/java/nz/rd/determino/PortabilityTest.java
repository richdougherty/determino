package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.dcl.FinalFields;
import examples.dcl.LazyInit;
import examples.dcl.Memoize;
import examples.queues.MpscLinkedQueue;
import examples.queues.SpscRing;
import java.util.Set;
import java.util.stream.Stream;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Works on x86, breaks on ARM: a table of programs under TSO and ARM. Each row says whether the variant fails on each;
 * one that doesn't must give only its correct result, one that does must be made to fail, its schedule replaying.
 */
class PortabilityTest {
    static Stream<Arguments> rows() {
        return Stream.of(
                Arguments.of(LazyInit.class, "race", "VOLATILE", "42 42", false, false),
                Arguments.of(LazyInit.class, "race", "BROKEN", "42 42", false, true),
                Arguments.of(LazyInit.class, "race", "PUBLISH_EARLY", "42 42", true, true),
                Arguments.of(Memoize.class, "race", "FAITHFUL", "1 1 calls=1", false, false),
                Arguments.of(Memoize.class, "race", "FLAG_FIRST", "1 1 calls=1", true, true),
                Arguments.of(FinalFields.class, "race", "RELY_FINAL", "42 42", false, false),
                Arguments.of(FinalFields.class, "race", "RELY_DEEP", "42 42", false, false),
                Arguments.of(FinalFields.class, "race", "ESCAPE", "42 42", true, true),
                Arguments.of(SpscRing.class, "scenario", "NONE", "123456", false, false),
                Arguments.of(SpscRing.class, "scenario", "PLAIN_TAIL", "123456", false, true),
                Arguments.of(SpscRing.class, "scenario", "PLAIN_HEAD_READ", "123456", false, true),
                Arguments.of(SpscRing.class, "scenario", "TAIL_FIRST", "123456", true, true),
                Arguments.of(MpscLinkedQueue.class, "scenario", "NONE", "ok", false, false),
                Arguments.of(MpscLinkedQueue.class, "scenario", "PLAIN_LINK", "ok", false, true),
                // Followed with a plain load: the address dependency orders it on both.
                Arguments.of(MpscLinkedQueue.class, "scenario", "PLAIN_NEXT_READ", "ok", false, false));
    }

    @ParameterizedTest(name = "{0} {2}: fails on x86 {4}, on ARM {5}")
    @MethodSource("rows")
    void onHardware(Class<?> c, String method, String variant, String correct, boolean failsOnX86, boolean failsOnArm) {
        // Under 2026-12-minimal: the bare models are the CPUs. 2026-12-typical adds C2's layer (TSO runs as HOTSPOT_X86), under which
        // racy plain publication (PLAIN_TAIL, PLAIN_NEXT_READ) can fail on x86 too.
        check(Scenario.of(c, method, variant).memoryModel(MemoryModel.X86_64).edition(Edition.E2026_12_MINIMAL), "x86", failsOnX86, correct, variant);
        check(Scenario.of(c, method, variant).memoryModel(MemoryModel.ARM64).edition(Edition.E2026_12_MINIMAL), "ARM", failsOnArm, correct, variant);
    }

    private static void check(Scenario s, String name, boolean fails, String correct, String variant) {
        if (fails) {
            for (int seed = 0; seed < 400; seed++) {
                Outcome o = s.run(Oracle.random(seed, 0.3));
                if (o.kind() == Outcome.Kind.PRUNED) {
                    continue; // A discarded run (a promise not kept), not a failure of the program, as in LibRuns.
                }
                if (!o.label().equals(correct)) {
                    assertEquals(o.label(), s.replay(o.schedule()).label(), variant + " on " + name + ": its schedule replays");
                    return;
                }
            }
            assertTrue(false, variant + " was never made to fail on " + name);
        } else {
            assertEquals(Set.of(correct), LibRuns.outcomes(s, 60), variant + " on " + name); // PRUNED runs skipped.
        }
    }
}

package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import nz.rd.determino.interp.Platform.Arch;
import nz.rd.determino.interp.Platform.Tier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * What a monitor's entry and exit order goes by the monitor's state (jit.MonitorCode, from the spec's
 * spec/monitor-states.md). The three outcomes the page reports as seen on x86-64, and their controls.
 */
@Tag("slow")
class MonitorStatesTest {
    private static Set<String> outcomes(Arch arch, int jdk, String program) {
        Platform p = new Platform(arch, Platform.Vm.HOTSPOT, Tier.C2, jdk, Platform.Os.LINUX);
        Referee referee = new Referee(p, PlainTest.SOURCE);
        referee.states = true;
        referee.compile = "never";
        Referee.Search s = referee.search("probe.mon." + program, 60_000);
        System.out.println(program + " on " + p + ": " + s.runs() + " runs, " + s.outcomes().keySet());
        assertTrue(s.exhaustive(), program + " on " + p + ": the search reached its bound");
        return s.outcomes().keySet();
    }

    /** JDK 25: a nested entry touches only the thread's lock stack. JDK 21: its compare-and-swap still runs. */
    @Test
    void aNestedEntryOrdersNothingOn25() {
        assertTrue(outcomes(Arch.X86_64, 25, "NestedSB").contains("0,0"));
        assertTrue(!outcomes(Arch.X86_64, 21, "NestedSB").contains("0,0"));
    }

    /** JDK 21, C2, x86-64: the exit of an inflated monitor is a plain store. Not inflated, or on 25, it orders. */
    @Test
    void theExitOfAnInflatedMonitorIsAPlainStoreOn21() {
        assertTrue(outcomes(Arch.X86_64, 21, "ExitSBInflated").contains("0,0"));
        assertTrue(!outcomes(Arch.X86_64, 21, "ExitSB").contains("0,0"));
        assertTrue(!outcomes(Arch.X86_64, 25, "ExitSBInflated").contains("0,0"));
    }

    /** Whatever the state, a monitor still excludes: the counter under it loses no update on any processor. */
    @Test
    void aMonitorStillExcludes() {
        for (Arch arch : new Arch[] {Arch.X86_64, Arch.AARCH64, Arch.PPC64, Arch.WEAKEST}) {
            for (int jdk : new int[] {21, 25}) {
                if (arch == Arch.WEAKEST && jdk == 25) {
                    continue;
                }
                assertEquals(Set.of("2"), outcomes(arch, jdk, "Counter"), arch + " " + jdk);
                assertEquals(Set.of("2"), outcomes(arch, jdk, "CounterInflated"), arch + " " + jdk + " inflated");
            }
        }
    }
}

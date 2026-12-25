package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Two models of each processor written apart, held against each other: the out-of-order core (cpu.Core) and the
 * earlier ones (a store buffer for x86-64; views and promises for AArch64). Each search must end, and the two sets of
 * outcomes must be the same. If the earlier models are ever removed, this goes with them: see cpu/AGENTS.md.
 */
class CoreAgainstViewsTest {
    private static final Platform X86 = new Platform(Platform.Arch.X86_64, Platform.Vm.HOTSPOT, Platform.Tier.C2, 21, Platform.Os.LINUX);
    private static final Platform ARM = new Platform(Platform.Arch.AARCH64, Platform.Vm.HOTSPOT, Platform.Tier.C2, 21, Platform.Os.LINUX);

    private static Set<String> outcomes(Platform p, String program, boolean views) {
        if (views) {
            System.setProperty("interp.memory", "views");
        }
        try {
            Referee.Search s = new Referee(p, PlainTest.SOURCE).search(program, 150_000);
            assertTrue(s.exhaustive(), program + " on " + p + ": the search did not end");
            return s.outcomes().keySet();
        } finally {
            System.clearProperty("interp.memory");
        }
    }

    @Test
    void x86() {
        for (String program : new String[] {"probe.SB", "probe.MP", "probe.LB", "probe.SBVolatile", "probe.AddrMP", "probe.GuardedPublish"}) {
            assertEquals(outcomes(X86, program, true), outcomes(X86, program, false), program);
        }
    }

    @Tag("slow")
    @Test
    void aarch64() {
        for (String program : new String[] {"probe.LB", "probe.LBData", "probe.LBVolatile", "probe.AddrMP", "probe.GuardedPublish"}) {
            assertEquals(outcomes(ARM, program, true), outcomes(ARM, program, false), program);
        }
    }
}

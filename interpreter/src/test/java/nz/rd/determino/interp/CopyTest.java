package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import nz.rd.determino.interp.Platform.Arch;
import nz.rd.determino.interp.Platform.Tier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** An array copy is the accesses its code makes (jit.CopyCode, from the spec's spec/copies-and-fills.md). */
@Tag("slow")
class CopyTest {
    private static Set<String> outcomes(Arch arch, String program) {
        Referee referee = new Referee(Platform.hotspot(arch, Tier.C2), PlainTest.SOURCE);
        referee.states = true;
        referee.compile = "never";
        referee.predictions = 0;
        Referee.Search s = referee.search("probe.copy." + program, 100_000);
        System.out.println(program + " on " + arch + ": " + s.runs() + " runs, " + s.outcomes().keySet());
        assertTrue(s.exhaustive(), program + " on " + arch + ": the search reached its bound");
        return s.outcomes().keySet();
    }

    /** CF4: an AArch64 short copy loads and stores the middle element twice; x86-64's does not. */
    @Test
    void aShortCopyOnAArch64CanStoreTwoValuesToOneElement() {
        assertTrue(outcomes(Arch.AARCH64, "TwoValues").contains("5,7"));
        assertTrue(!outcomes(Arch.X86_64, "TwoValues").contains("5,7"));
    }

    /** CF3: upwards in one array the copy goes from the end, which x86-64 shows to a reader. */
    @Test
    void anOverlappingCopyUpwardsIsSeenFromTheEnd() {
        assertTrue(outcomes(Arch.X86_64, "FromTheEnd").contains("last new,first old"));
    }
}

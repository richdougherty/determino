package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import nz.rd.determino.interp.Platform.Arch;
import nz.rd.determino.interp.Platform.Tier;
import org.junit.jupiter.api.Test;

/**
 * Initializing the JDK's classes before the first thread starts makes up no outcome: where the program meets what
 * such an initializer touched before it uses the class, the class is initialized where the program comes to it.
 */
class EarlyInitTest {
    @Test
    void anInitializerReadsWhatTheProgramWroteBeforeIt() {
        for (Platform p : List.of(Platform.sequential(), Platform.hotspot(Arch.X86_64, Tier.C2), Platform.hotspot(Arch.AARCH64, Tier.C2))) {
            Referee r = new Referee(p, PlainTest.SOURCE);
            Referee.Search early = r.search("probe.left.EarlyReads", 2_000);
            assertEquals(Set.of("2"), early.outcomes().keySet(), p + ": " + early);
            assertEquals(true, early.exhaustive(), p + ": " + early);
            assertEquals(true, early.leftOut().contains(Referee.LeavesOut.JDK_INITIALIZATION), p + ": " + early);
        }
    }
}

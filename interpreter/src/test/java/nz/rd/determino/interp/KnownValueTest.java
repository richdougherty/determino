package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.interp.Platform.Arch;
import nz.rd.determino.interp.Platform.Tier;
import org.junit.jupiter.api.Test;

/**
 * A field handed to another thread and back by plain fields, every access of it in order: no two race, so the place
 * is quiet, and yet compiled code may give the second read the first's value (the probe is the speed branch's, which
 * found that "no choice at a quiet place" lost this). The choice is asked wherever another thread has written the
 * field (jit.Knows.use).
 */
class KnownValueTest {
    private static Referee.Search search(Platform p, String compile, boolean states) {
        Referee referee = new Referee(p, PlainTest.SOURCE);
        referee.compile = compile;
        referee.states = states;
        referee.predictions = 0;
        Referee.Search s = referee.search("probe.left.KnownValue", 50_000);
        System.out.println("KnownValue on " + p + " compile " + compile + (states ? " states: " : ": ") + s.runs() + " runs, " + s.outcomes().keySet());
        assertEquals(true, s.exhaustive(), "the search reached its bound");
        return s;
    }

    @Test
    void theSecondReadMayHaveTheFirstsValueWhenCompiled() {
        Platform x86 = Platform.hotspot(Arch.X86_64, Tier.C2);
        for (boolean states : new boolean[] {false, true}) {
            assertEquals(true, search(x86, "choice", states).outcomes().containsKey("0,1,0"), "compiled: the old value");
            assertEquals(false, search(x86, "never", states).outcomes().containsKey("0,1,0"), "interpreted: every read is made");
        }
    }
}

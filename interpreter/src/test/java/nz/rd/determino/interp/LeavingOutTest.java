package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import nz.rd.determino.interp.Platform.Arch;
import nz.rd.determino.interp.Platform.Tier;
import org.junit.jupiter.api.Test;

/**
 * A search leaves runs out in three ways (Referee: states seen, sleep sets, only places raced on). Each has a switch,
 * and on programs small enough the outcomes must be the same whichever are on: with all off the search is every
 * choice at every access.
 */
class LeavingOutTest {
    private static Set<String> outcomes(Platform p, String program, boolean states, boolean sleepSets, boolean racedOnly, int bound) {
        Referee referee = new Referee(p, PlainTest.SOURCE);
        referee.states = states;
        referee.sleepSets = sleepSets;
        referee.racedPlacesOnly = racedOnly;
        referee.compile = "never";
        referee.predictions = 0;
        Referee.Search s = referee.search(program, bound);
        System.out.println(program + " on " + p + (states ? " states" : "") + (sleepSets ? " sleep" : "") + (racedOnly ? " raced" : "")
                + ": " + s.runs() + " runs, " + s.outcomes().keySet());
        assertTrue(s.exhaustive(), program + " on " + p + ": the search reached its bound");
        return s.outcomes().keySet();
    }

    @Test
    void theSameOutcomesWhicheverAreOn() {
        for (Platform p : new Platform[] {Platform.sequential(), Platform.hotspot(Arch.X86_64, Tier.C2)}) {
            for (String program : new String[] {"probe.SB", "probe.LostUpdate"}) {
                Set<String> usual = outcomes(p, program, false, true, true, 20_000);
                assertEquals(usual, outcomes(p, program, true, true, true, 20_000), "by states seen");
                // With neither sleep sets nor states seen a search is every order of the steps: on x86-64 SB did not
                // end within 200,000 runs (all four outcomes found), so that and "every access a step" are held
                // against the others on the sequential machine only.
                if (p.arch() == Arch.SEQUENTIAL) {
                    assertEquals(usual, outcomes(p, program, false, false, true, 200_000), "without sleep sets");
                    assertEquals(usual, outcomes(p, program, true, false, false, 200_000), "every access a step, by states seen");
                }
            }
        }
    }
}

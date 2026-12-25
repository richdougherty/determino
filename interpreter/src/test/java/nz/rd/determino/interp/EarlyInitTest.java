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

    /**
     * The same as a race: both outcomes, and the class that was taken out of the early ones is initialized as one
     * step where a thread first uses it. Step by step its initializer cost x86 some three thousand runs.
     */
    @Test
    void aRaceWithAnInitializerHasBothOutcomesInFewRuns() {
        for (Platform p : List.of(Platform.sequential(), Platform.hotspot(Arch.X86_64, Tier.C2))) {
            Referee r = new Referee(p, PlainTest.SOURCE);
            Referee.Search race = r.search("probe.left.EarlyRace", 2_000);
            assertEquals(Set.of("2", "3"), race.outcomes().keySet(), p + ": " + race);
            assertEquals(true, race.exhaustive(), p + ": " + race);
            assertEquals(true, r.allRuns < 1_000, p + ": " + r.allRuns + " runs");
            assertEquals(List.of("java/util/concurrent/ForkJoinPool"), r.notEarly, p.toString());
        }
    }
}

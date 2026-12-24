package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.litmus.Litmus;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Needed departures against plain search on real bytecode, where some departures are of the other kind: a stale
 * read under the JMM is how a step turns out, not who steps. The outcome sets must be the same.
 */
@Tag("slow") // Minutes: left out of -Pquick.
class ReductionOnModelsTest {
    @Test
    void neededDeparturesIsExactWithStaleReadsInPlay() {
        long plainRuns = 0, neededRuns = 0;
        for (String test : new String[] {"SB", "MP", "MP_volatile", "MP_releaseAcquire", "CoRR", "MP_releaseDependency", "MP_otherReference", "WRC",
                "SB_fullFence", "MP_fences", "MP_writerFenceOnly"}) {
            for (int model = 0; model < 3; model++) {
                Scenario s = Scenario.of(Litmus.class, test);
                // The JMM's letter (without the dependency ordering 2026-12-typical gives), and the JMM with it (what was JMM_DEPENDENCIES).
                s = model == 0 ? s.memoryModel(MemoryModel.X86_64) : model == 2 ? s.memoryModel(MemoryModel.JMM).dependencyOrdering()
                        : s.memoryModel(MemoryModel.JMM).dependencyOrdering(false);
                long[] runs = same(s, test + " under model " + model);
                plainRuns += runs[0];
                neededRuns += runs[1];
            }
        }
        System.out.println("litmus at bound 2: plain " + plainRuns + " runs, needed departures " + neededRuns);
    }

    /** On ARM, where stores are placed as well as reads made stale: both are departures of the other kind. */
    @Test
    void neededDeparturesIsExactOnArm() {
        long plainRuns = 0, neededRuns = 0;
        for (String test : new String[] {"SB", "MP", "MP_fences", "MP_releaseDependency", "WRC_data", "WRC_independent", "CoRR"}) {
            long[] runs = same(Scenario.of(Litmus.class, test).memoryModel(MemoryModel.ARM64), test + " on ARM");
            plainRuns += runs[0];
            neededRuns += runs[1];
        }
        System.out.println("ARM litmus at bound 2: plain " + plainRuns + " runs, needed departures " + neededRuns);
    }

    /**
     * With load buffering: a read that is promised a value is a departure of the other kind too, and a run whose
     * promise isn't kept is discarded by both searches.
     */
    @Test
    void neededDeparturesIsExactWithPromisesInPlay() {
        long plainRuns = 0, neededRuns = 0;
        for (String test : new String[] {"LB", "LB_control", "LB_bothAfterRead", "SB", "MP", "CoRR", "WRC"}) {
            for (int model = 0; model < 2; model++) {
                Scenario s = Scenario.of(Litmus.class, test);
                long[] runs = same(model == 0 ? s.memoryModel(MemoryModel.JMM).dependencyOrdering(false).loadBuffering() : s.memoryModel(MemoryModel.ARM64).loadBuffering(), test + " with load buffering, " + (model == 0 ? "the JMM" : "ARM"));
                plainRuns += runs[0];
                neededRuns += runs[1];
            }
        }
        System.out.println("litmus with load buffering at bound 2: plain " + plainRuns + " runs, needed departures " + neededRuns);
    }

    /**
     * Lost before ARM's writes said that each takes a place in memory's one order: T1's writes going before T2's
     * raced with nothing by their locations, the departure was dropped, and with it the only run within two
     * departures where {@code z = 1} is earlier in that order than {@code x = 1} and the reader sees it.
     */
    @Test
    void writesToDifferentLocationsDoNotCommuteOnArm() {
        Scenario s = Scenario.of(examples.litmus.WriteOrder.class, "race").memoryModel(MemoryModel.ARM64);
        same(s, "WriteOrder on ARM");
        assertEquals(true, s.explore(2, Reduction.NEEDED_DEPARTURES).outcomes().containsKey("1 0"));
    }

    private static long[] same(Scenario s, String what) {
        SearchResult plain = s.explore(2, Reduction.NONE);
        SearchResult needed = s.explore(2, Reduction.NEEDED_DEPARTURES);
        assertEquals(plain.outcomes().keySet(), needed.outcomes().keySet(), what);
        return new long[] {plain.runs(), needed.runs()};
    }
}

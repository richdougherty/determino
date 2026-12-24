package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.StoreBufferingAfterWork;
import java.util.Map;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Schedule;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A schedule a bounded search found replays to the run the search made. The search runs without fairness (a forced step
 * would be a departure its bound doesn't count), and a run with it can go another way: the schedule then says that it
 * was made without, and is replayed so.
 */
@Tag("reproducer")
class SearchReplayTest {
    /**
     * Store buffering where T2 makes 20 stores between its store and its read: under X86_64 the search finds 0 0 by
     * keeping T1's store in its buffer past T2's read, more than the 16 steps after which fairness would drain an
     * overdue buffer.
     */
    @Test
    void aStoreKeptInItsBufferPastTheEagerPatienceReplaysAsFound() {
        Scenario sb = Scenario.of(StoreBufferingAfterWork.class, "run", 20).memoryModel(MemoryModel.X86_64);
        Map<String, Schedule> found = sb.explore(1, Reduction.NEEDED_DEPARTURES).schedules();
        assertTrue(found.keySet().stream().anyMatch(l -> l.contains("0 0")), found.keySet().toString());
        for (Map.Entry<String, Schedule> e : found.entrySet()) {
            Outcome replayed = sb.replay(e.getValue());
            assertEquals(e.getKey(), replayed.label(), e.getValue().toString());
        }
    }

    /** {@code s} as it was before a schedule could say that its run was made without fairness. */
    private static Schedule fair(Schedule s) {
        return new Schedule(s.departures(), s.assumed(), s.options(), s.edition(), s.engine(), s.holds());
    }

    /** Time stood still for longer than a run with fairness lets it: the replay said "moved" for a run that said "still". */
    @Test
    void aRunInWhichTimeStoodStillReplaysAsFound() {
        Scenario s = Scenario.of(examples.StoodStill.class, "run", 1_500).memoryModel(MemoryModel.SEQUENTIAL);
        Outcome found = s.explore(0, Reduction.NEEDED_DEPARTURES).outcomes().get("still");
        assertTrue(found.schedule().text().contains("\n# fairness: none\n"), found.schedule().text());
        Schedule pasted = Schedule.parse(found.schedule().text());
        assertEquals(found.schedule(), pasted);
        assertEquals("still", s.replay(pasted).label());
        assertEquals("still", s.run(nz.rd.determino.run.Oracle.replay(pasted, false)).label());
        assertEquals("still", s.shrink(pasted, o -> o.label().equals("still")).label());
        assertEquals("moved", s.replay(fair(pasted)).label());
        // Only where it matters: a run of fewer steps is the same either way, and its schedule says nothing.
        Outcome fewer = Scenario.of(examples.StoodStill.class, "run", 100).memoryModel(MemoryModel.SEQUENTIAL)
                .explore(0, Reduction.NEEDED_DEPARTURES).outcomes().get("still");
        assertEquals(false, fewer.schedule().unfair());
    }

    /** Not only over a thousand steps: a store stays in its buffer over a loop of a dozen turns, longer than fairness leaves one there. */
    @Test
    void aStoreHeldInItsBufferOverALoopReplays() {
        Scenario s = Scenario.of(StoreBufferingAfterWork.class, "run", 12).edition(Edition.E2026_12_MINIMAL).memoryModel(MemoryModel.X86_64);
        Outcome found = s.search().bound(3).until(o -> o.label().equals("0 0")).run().sought().orElseThrow();
        assertTrue(found.schedule().unfair(), found.schedule().text());
        assertEquals("0 0", s.replay(found.schedule()).label());
        org.junit.jupiter.api.Assertions.assertNotEquals("0 0", s.replay(fair(found.schedule())).label());
    }

    /** Every outcome of a search, over programs of several kinds, replays to its own label; a few only because they say so. */
    @Test
    void everyOutcomeFoundReplaysToItself() {
        int others = 0;
        for (Scenario program : new Scenario[] {
                Scenario.main(examples.RacyCounter.class), Scenario.main(examples.TimedWait.class),
                Scenario.of(StoreBufferingAfterWork.class, "run", 20), Scenario.of(examples.StoodStill.class, "run", 1_500),
                Scenario.of(examples.litmus.Litmus.class, "MP"), Scenario.of(examples.litmus.Litmus.class, "IRIW")}) {
            for (MemoryModel m : new MemoryModel[] {MemoryModel.SEQUENTIAL, MemoryModel.X86_64, MemoryModel.ARM64, MemoryModel.JMM}) {
                Scenario s = program.edition(Edition.E2026_12_TYPICAL).memoryModel(m);
                for (Outcome found : s.explore(2, Reduction.NEEDED_DEPARTURES, 200).outcomes().values()) {
                    assertEquals(found.label(), s.replay(found.schedule()).label(), m + " " + found.schedule().text());
                    if (!s.replay(fair(found.schedule())).label().equals(found.label())) {
                        others++;
                    }
                }
            }
        }
        assertTrue(others > 0, "no schedule needed to say that its run was made without fairness: the test shows nothing");
    }
}

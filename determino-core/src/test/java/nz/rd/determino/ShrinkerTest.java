package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.juc.MapCounting;
import examples.litmus.Litmus;
import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Schedule;
import nz.rd.determino.internal.engine.Shrinker;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** A failing schedule shrunk to the departures from the usual order it needs. */
@Tag("reproducer")
class ShrinkerTest {
    private static Outcome shrunk(Scenario s, String outcome) {
        Outcome found = null;
        for (int seed = 0; seed < 200 && found == null; seed++) {
            Outcome o = s.run(Oracle.random(seed, 0.3));
            if (o.label().equals(outcome)) {
                found = o;
            }
        }
        assertNotNull(found, outcome + " not found");
        Outcome r = s.shrink(found.schedule(), o -> o.label().equals(outcome));
        // The shrunk schedule replays, strictly, to the same outcome.
        assertEquals(outcome, s.replay(r.schedule()).label());
        return r;
    }

    private static Scenario mapCounting() {
        return Scenario.of(MapCounting.class, "scenario", "GET_THEN_PUT");
    }

    /**
     * Shrinking replays as replay() does: under the edition the schedule records. Message passing on plain fields
     * fails under X86_64 only with the compiler layer, which 2026-12-typical has and 2026-12-minimal hasn't.
     */
    @Test
    void aScheduleShrinksUnderTheEditionItRecords() {
        Scenario minimal = Scenario.of(Litmus.class, "MP").edition(Edition.E2026_12_MINIMAL).memoryModel(MemoryModel.X86_64);
        Outcome r = shrunk(minimal.edition(Edition.E2026_12_TYPICAL), "1 0");
        assertEquals("1 0", minimal.replay(r.schedule()).label());
        assertEquals("1 0", minimal.replay(minimal.shrink(r.schedule(), o -> o.label().equals("1 0")).schedule()).label());
    }

    /**
     * Shrinking finds a local minimum, so where it ends depends on the run it starts from: most of the runs that lose an
     * update come down to the two preemptions it takes, and the rest to a few more. None comes down to fewer.
     */
    @Test
    void mostLostUpdatesComeDownToTwoPreemptions() {
        Scenario s = mapCounting();
        List<Schedule> two = new ArrayList<>();
        int lost = 0;
        for (int seed = 0; lost < 30; seed++) {
            assertTrue(seed < 400, "only " + lost + " lost updates in 400 runs");
            Outcome o = s.run(Oracle.random(seed, 0.3));
            if (!o.label().equals("w=5")) {
                continue;
            }
            lost++;
            Schedule r = s.shrink(o.schedule(), x -> x.label().equals("w=5")).schedule();
            assertEquals("w=5", s.replay(r).label());
            assertTrue(r.departures().size() >= 2, r.toString());
            if (r.departures().size() == 2) {
                two.add(r);
            }
        }
        assertTrue(two.size() > lost / 2, two.size() + " of " + lost);
        // Between the get and the put, the other thread runs; then back. Both are choices of who runs next.
        for (Schedule r : two) {
            assertTrue(r.departures().stream().allMatch(d -> d.value() instanceof String && d.description().contains(" goes before ")), r.toString());
        }
    }

    @Test
    void aStaleReadUnderArmIsTheWholeStory() {
        Outcome r = shrunk(Scenario.of(Litmus.class, "MP").memoryModel(MemoryModel.ARM64), "1 0");
        assertEquals(1, r.schedule().departures().size(), r.schedule().departures().toString());
        // A read's outcome, not a preemption.
        Schedule.Departure d = r.schedule().departures().get(0);
        assertTrue(d.description().matches("T2: read of .*\\.x: 0 \\(usually: 1\\)"), d.toString());
    }

    @Test
    void theCooperativeOutcomeNeedsNoDepartures() {
        assertEquals(0, shrunk(mapCounting(), "w=6").schedule().departures().size());
    }

    @Test
    void aScheduleThatDoesNotFailIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> Shrinker.shrink(mapCounting().body(), new Schedule(List.of()), o -> false));
    }
}

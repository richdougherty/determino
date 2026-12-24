package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.Timers;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/** java.util.Timer is always inside, on virtual time. */
class TimerTest {
    /**
     * Under 2026-12-minimal: tasks fire exactly on the tick, and the task due now runs within main's 10 ms sleep. 2026-12-typical's
     * busyTime lets time pass while a thread computes (late ticks; a timer thread descheduled between taking the task
     * and running it, so cancelled=false ran=0), as a real JVM may.
     */
    private static Scenario timers(String method) {
        return Scenario.of(Timers.class, method).edition(Edition.E2026_12_MINIMAL);
    }

    @Test
    void tasksFireOnVirtualTimeTheSameEveryRun() {
        Scenario s = timers("schedule");
        for (long seed = 0; seed < 5; seed++) {
            Outcome o = s.run(seed == 0 ? Oracle.usual() : Oracle.random(seed, 0.3));
            assertEquals("[rep0@100, rep1@400, Timer-0 once@500, rep2@700]", o.label(), "seed " + seed);
        }
    }

    /** What holds whichever of the two due at 1000 ms goes first: every task fired on virtual time, and replays. */
    @Test
    void tasksFireOnVirtualTimeUpToTheTie() {
        Scenario s = timers("schedule");
        for (long seed = 0; seed < 5; seed++) {
            Outcome o = s.run(seed == 0 ? Oracle.usual() : Oracle.random(seed, 0.3));
            assertEquals(true, o.label().equals("[rep0@100, rep1@400, Timer-0 once@500, rep2@700]")
                    || o.label().equals("[rep0@100, rep1@400, Timer-0 once@500, rep2@700, rep3@1000]"), "seed " + seed + ": " + o.label());
            assertEquals(o.label(), s.replay(o.schedule()).label());
        }
    }

    @Test
    void cancelRacingADueTaskIsExploredAndConsistent() {
        Set<String> outcomes = new TreeSet<>();
        Scenario s = timers("cancelRace");
        for (long seed = 0; seed < 20; seed++) {
            outcomes.add(s.run(Oracle.pct(seed, 3, 200)).label());
        }
        // cancel() is true exactly when the task hadn't run; both orders occur.
        assertEquals(Set.of("cancelled=true ran=0", "cancelled=false ran=1"), outcomes);
        // And an exhaustive search within two departures finds both, and nothing else.
        SearchResult r = s.explore(2, Reduction.NEEDED_DEPARTURES, 20_000);
        assertEquals(Set.of("cancelled=true ran=0", "cancelled=false ran=1"), r.outcomes().keySet());
    }
}

package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * Time passes only when nothing can step, by default: a timeout never fires while there is work, so it can't hide
 * a race behind a delay. A spinning thread is waiting, not working, where it says so (a spin hint, a yield) or where
 * the scenario names it. Time that may pass while threads are busy (busyTime, for timeouts the work would beat) is
 * 2026-12-typical's, the default, and an opt-in under 2026-12-minimal.
 */
class TimeTest {
    private static Set<String> random(Scenario s, int seeds) {
        Set<String> seen = new TreeSet<>();
        for (int seed = 0; seed < seeds; seed++) {
            seen.add(s.run(Oracle.random(seed, 0.3)).label());
        }
        return seen;
    }

    /** As the JDK has them: a join for no time doesn't wait, a negative sleep returns, a sub-millisecond one sleeps. */
    @Test
    void durationJoinsAndSleepsAtTheirEdges() {
        assertEquals("join(0)=false join(-5ms)=false waited=false unstarted IllegalThreadStateException sleep(-1ms) waited=false"
                + " sleep(500ns) waited=true ended=true", Scenario.main(examples.DurationWaits.class).run(Oracle.usual()).label());
    }

    @Test
    void aTimeoutNeverBeatsWorkInProgress() {
        // Under 2026-12-minimal: no busyTime, so time passes only while every thread waits.
        Scenario s = Scenario.of(examples.spin.Spinning.class, "timedJoin").edition(Edition.E2026_12_MINIMAL);
        assertEquals(Set.of("joined"), random(s, 30));
        // With time free to pass while the worker runs, the timeout can win.
        SearchResult busy = s.busyTime().explore(2, Reduction.NEEDED_DEPARTURES, 5_000);
        assertTrue(busy.outcomes().containsKey("timed out with work to do"), busy.outcomes().keySet().toString());
        // 2026-12-typical, the default, has busyTime: there a random run can time out too.
        Set<String> faithful = random(Scenario.of(examples.spin.Spinning.class, "timedJoin"), 30);
        assertTrue(faithful.contains("timed out with work to do"), faithful.toString());
    }

    @Test
    void aSpinnerWithAHintIsWaiting() {
        assertEquals("waited", Scenario.of(examples.spin.Spinning.class, "hinted").run(Oracle.usual()).label());
    }

    @Test
    void aBareSpinnerIsWaitingBecauseItsLoopOnlyLooks() {
        // The loop reads the clock, twice running, and does nothing else: it is waiting for it, with no hint and
        // without the scenario saying so (it used to be busy for ever: a step limit). Saying so still works.
        Outcome bare = Scenario.of(examples.spin.Spinning.class, "bare").run(Oracle.usual());
        assertEquals("waited", bare.label(), bare.kind().toString());
        assertEquals("waited", Scenario.of(examples.spin.Spinning.class, "bare").spinWaits("examples.spin.Spinning#bare").run(Oracle.usual()).label());
    }

    @Test
    void timeUnitsSleepsWaitsAndJoinsAreTheRunsOwn() {
        // With java.util.concurrent.* not UNDER_TEST, TimeUnit is the JDK's own code, whose sleep, timedWait and
        // timedJoin are the host's Thread.sleep, Object.wait and Thread.join: they used to end the run LOST_CONTROL, throw (the monitor
        // is the run's), or not join at all.
        Scenario s = Scenario.of(examples.timing.Wrappers.class, "timeUnitSleep");
        assertEquals("slept 300 2000 2", s.run(Oracle.usual()).label());
        assertEquals("waited 100 notified", Scenario.of(examples.timing.Wrappers.class, "timedWait").run(Oracle.usual()).label());
        assertEquals("alive=true then=false", Scenario.of(examples.timing.Wrappers.class, "timedJoin").run(Oracle.usual()).label());
        assertEquals("interrupted", Scenario.of(examples.timing.Wrappers.class, "interruptedTimeUnitSleep").run(Oracle.usual()).label());
        // Inside, TimeUnit's own code calls the run's Thread.sleep.
        assertEquals("slept 300 2000 2", s.treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).run(Oracle.usual()).label());
    }

    @Test
    void theOtherWrappersOfSleepWaitJoinAndParkAreTheRunsOwn() {
        assertEquals("joined=true name=built took>=true", Scenario.of(examples.timing.Wrappers.class, "others").run(Oracle.usual()).label());
    }

    /** Found by the escape detector (EscapesTest): these read the host's clock in the JDK's own code. */
    @Test
    void dateCalendarTwoDigitYearsAndZipEntriesTakeTheRunsTime() {
        assertEquals("946684800000 946684800000 2000 1925 946684800000",
                Scenario.of(examples.Times.class, "legacy").run(Oracle.usual()).label());
    }

    /** They gave the host's: Clock.system(zone), Clock.tickSeconds(zone), InstantSource.system(), Chronology.dateNow(). */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void everyClockAndCalendarOfJavaTimeTakesTheRunsTime() {
        assertEquals(
                """
                2000-01-02T12:01:01.001Z
                2000-01-02T12:01:01.001Z
                2000-01-02T12:01:01Z
                2000-01-02T12:01:00Z
                2000-01-02T12:01:01.001Z
                2000-01-02
                2000-01-03
                Japanese Heisei 12-01-02
                Japanese Heisei 12-01-03
                Minguo ROC 89-01-02
                Minguo ROC 89-01-03
                ThaiBuddhist BE 2543-01-02
                ThaiBuddhist BE 2543-01-03
                Hijrah-umalqura AH 1420-09-25
                Hijrah-umalqura AH 1420-09-26
                ThaiBuddhist BE 2543-01-02
                ThaiBuddhist BE 2543-01-03""",
                Scenario.of(examples.Times.class, "otherClocks").run(Oracle.usual()).label());
    }

    @Test
    void sleepsAndTimedWaitsTakeTheRunsTime() {
        String[] none = new String[0];
        assertEquals("slept 1500ms now 2000-01-01T00:00:01.500Z", Scenario.of(examples.Clocks.class, "main", (Object) none).run(Oracle.usual()).label());
        assertEquals("waited 350ms, sleeper alive true joined at 10250ms",
                Scenario.of(examples.TimedWait.class, "main", (Object) none).run(Oracle.usual()).label());
    }
}

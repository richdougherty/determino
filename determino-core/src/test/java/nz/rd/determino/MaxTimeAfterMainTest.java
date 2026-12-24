package nz.rd.determino;

import java.time.Duration;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.Lingering;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * A run whose entry method has returned but whose non-daemon thread sleeps in a loop for ever: it ends after a minute
 * of virtual time. {@code Scenario.timeLimit} bounds the run's virtual time, counted from its start, and ends it sooner.
 */
class MaxTimeAfterMainTest {
    private static Outcome run(Scenario s) {
        return s.run(Oracle.usual());
    }

    @Test
    void aLingeringTickerIsLeftAfterAMinute() {
        for (Scenario s : new Scenario[] {
            Scenario.of(Lingering.class, "ticker"), Scenario.of(Lingering.class, "ticker").timeLimit(Duration.ofSeconds(600))
        }) {
            Outcome o = run(s);
            assertEquals("FINISHED main returned", o.toString());
            assertTrue(o.virtualNanos() >= 60_000_000_000L && o.virtualNanos() <= 61_000_000_000L, "at " + o.virtualNanos());
        }
    }

    @Test
    void theLimitIsSettable() {
        Outcome o = run(Scenario.of(Lingering.class, "ticker").timeLimit(Duration.ofSeconds(5)));
        assertEquals(Outcome.Kind.TIME_LIMIT, o.kind(), o.label());
        assertTrue(o.virtualNanos() <= 5_000_000_000L + 10_000_000, o.label() + " at " + o.virtualNanos());
        assertTrue(o.detail().contains("5000 ms"), o.detail());
    }

    @Test
    void threadsThatEndWithinTheLimitEndNormally() {
        assertEquals("main returned", run(Scenario.of(Lingering.class, "tickerForAMinute").timeLimit(Duration.ofSeconds(600))).label());
    }
}

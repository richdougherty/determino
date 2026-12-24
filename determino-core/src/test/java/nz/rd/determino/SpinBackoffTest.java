package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.SpinVsTimedJoin;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * A thread spinning alone for something only a timeout brings (a watchdog's timed join) reaches that timeout; a spin
 * with no timed wait ahead never ends, and the run stops at the step limit. A spin with a hint or a yield is waiting,
 * so time passes for the join; a bare spin is busy and is waiting only where the scenario says ({@code spinWaits}).
 */
class SpinBackoffTest {
    private static Scenario scenario(String how, long joinMillis) {
        Scenario s = Scenario.of(SpinVsTimedJoin.class, "run", how, joinMillis);
        return how.equals("busy") ? s.spinWaits("examples.SpinVsTimedJoin#lambda$run$0") : s;
    }

    @Test
    void aLoneSpinnerReachesAWatchdogsTimeout() {
        for (String how : new String[] {"spinWait", "yield", "busy"}) {
            for (long ms : new long[] {20, 2000}) {
                for (Oracle oracle : new Oracle[] {Oracle.usual(), Oracle.random(1, 0.3)}) {
                    Outcome o = scenario(how, ms).run(oracle);
                    assertEquals("R still spinning after " + ms + " ms", o.label(), how + " " + ms);
                }
            }
        }
    }

    @Test
    void spinningWithNoTimedWaitAheadNeverEnds() {
        // join(0): wait for ever. Any step limit shows it; the default (1,000,000) took seconds.
        Outcome o = scenario("busy", 0).stepLimit(20_000).run(Oracle.random(1, 0.3));
        assertEquals(Outcome.Kind.STEP_LIMIT, o.kind(), o.label());
    }
}

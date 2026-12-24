package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.timing.Lease;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.internal.engine.Config;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Explorer;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * Time that passes while threads are busy ({@code busyTime}): the clock as a departure going before a busy thread, by
 * {@code Fairness.maxPause} at a time (1 ms by default; 50 ms here, set on the engine's config). Searched within a
 * bound rather than sampled: each pause is a departure.
 *
 * <p>Reading the clock costs no time of itself. A spin with a hint or a yield, or a loop that only reads the clock,
 * counts as waiting, so time passes for it; a bare spin is busy, and time passes there only where the scenario says
 * ({@code spinWaits}). A loop that spins for ever without waiting ends at the step limit.
 */
class TimePassesTest {
    /** Pauses of up to 50 ms while threads are busy. */
    private static Config busy(Config c) {
        Engine.Fairness d = Engine.Fairness.DEFAULT;
        return c.busyTime(true).fairness(new Engine.Fairness(d.threadPatience(), d.eagerPatience(), d.lazyPatience(), 50_000_000, d.spin()));
    }

    private static Scenario lease(String variant) {
        return Scenario.of(Lease.class, "scenario", variant);
    }

    /**
     * Random runs with 50 ms pauses, each run's schedule replayed. (Not a bounded search: {@code Explorer} sets
     * {@code Fairness.NONE} after the caller's configuration, so its pauses are always 1 ms.)
     */
    private static Set<String> sample(Scenario s, int seeds) {
        Set<String> seen = new TreeSet<>();
        for (long seed = 0; seed < seeds; seed++) {
            Outcome o = Engine.run(s.body(), busy(new Config(Oracle.random(seed, 0.3))));
            Outcome again = Engine.run(s.body(), busy(new Config(Oracle.replay(o.schedule(), false))));
            assertEquals(o.label(), again.label(), "seed " + seed + " replays");
            seen.add(o.label());
        }
        return seen;
    }

    @Test
    void aBoundedSearchFindsTheLeaseRunningOut() {
        SearchResult r = Explorer.of(lease("UNCHECKED").body()).bound(3).reduction(Reduction.NEEDED_DEPARTURES).maxRuns(20_000).configure(TimePassesTest::busy).run();
        assertTrue(r.outcomes().containsKey("committed WITHOUT the lease"), r.outcomes().keySet().toString());
    }

    @Test
    void withoutItBusyWorkIsInstantAndTheLeaseNeverRunsOut() {
        Set<String> seen = new TreeSet<>();
        for (long seed = 0; seed < 20; seed++) {
            seen.add(lease("UNCHECKED").run(Oracle.random(seed, 0.3)).label());
        }
        assertEquals(Set.of("committed under the lease"), seen);
        assertEquals(Set.of("committed under the lease"), lease("UNCHECKED").explore(3, Reduction.NEEDED_DEPARTURES).outcomes().keySet());
    }

    @Test
    void withItALeaseRunsOutMidBatch() {
        Set<String> seen = sample(lease("UNCHECKED"), 200);
        assertTrue(seen.contains("committed WITHOUT the lease"), seen.toString());
    }

    @Test
    void aWorkerThatChecksItsLeaseNeverCommitsWithoutIt() {
        Set<String> seen = sample(lease("CHECKED"), 100);
        assertFalse(seen.contains("committed WITHOUT the lease"), seen.toString());
        assertTrue(seen.contains("committed under the lease"), seen.toString());
    }

    @Test
    void checkingAndThenActingLaterLetsTheLeaseRunOutInBetween() {
        Set<String> seen = sample(lease("CHECK_THEN_ACT"), 400);
        assertTrue(seen.contains("committed WITHOUT the lease"), seen.toString());
    }

    @Test
    void shortPausesDontTimeOutWhatRealTimeWouldntEither() {
        // A millisecond per pause (the default): the 100 ms term needs a hundred departures.
        SearchResult r = lease("UNCHECKED").busyTime().explore(3, Reduction.NEEDED_DEPARTURES, 20_000);
        assertEquals(Set.of("committed under the lease"), r.outcomes().keySet());
    }

    @Test
    void theDecisionIsReplayedExactly() {
        Scenario s = lease("UNCHECKED");
        for (long seed = 0; seed < 20; seed++) {
            Outcome a = Engine.run(s.body(), busy(new Config(Oracle.random(seed, 0.3))));
            Outcome b = Engine.run(s.body(), busy(new Config(Oracle.replay(a.schedule(), false))));
            assertEquals(a.label(), b.label(), "seed " + seed);
            assertEquals(a.steps(), b.steps(), "seed " + seed);
        }
    }

    /**
     * A spin of a few hundred turns, as the JDK's queues and exchangers make before they park, takes about as long
     * as it does on a JVM, so a timeout seconds away doesn't fire in it. (It took twice as long each turn from the
     * first, so 128 turns reached the joiner's 10 s deadline: the JSR-166 TCK's LinkedTransferQueue and
     * SynchronousQueue tests timed out waiting for a thread that had been interrupted.)
     */
    @Test
    void aBoundedSpinTakesMicrosecondsNotTheTimeout() {
        for (int spins : new int[] {128, 1024}) {
            assertEquals("ended within 10 ms", Scenario.of(examples.timing.BoundedSpin.class, "spin", spins).run(Oracle.usual()).label(), spins + " spins");
        }
    }

    /**
     * A sleeper among a thread polling the clock wakes on time. A loop that does nothing but read the clock is
     * waiting for it (each turn of spinning takes time), with or without the scenario naming the place.
     */
    @Test
    void aTimedWaitEndsWhenTimeHasPassedItEvenWhileOthersRun() {
        Scenario s = Scenario.main(examples.timing.SpinAndSleep.class);
        assertEquals("woke on time", s.run(Oracle.usual()).label());
        Scenario waiting = s.spinWaits("examples.timing.SpinAndSleep#main");
        for (long seed = 0; seed < 5; seed++) {
            assertEquals("woke on time", waiting.run(seed == 0 ? Oracle.usual() : Oracle.random(seed, 0.3)).label(), "seed " + seed);
        }
    }

    /** A thread spinning with yield, onSpinWait, or (where the scenario says it waits) nothing, lets a timed wait end. */
    @Test
    void spinningLetsATimedWaitEnd() {
        for (String how : new String[] {"yield", "hint", "busy"}) {
            for (long wait : new long[] {1, 1_000_000}) {
                Scenario s = Scenario.main(examples.timing.YieldForTimedWait.class, how, Long.toString(wait));
                if (how.equals("busy")) {
                    s = s.spinWaits("examples.timing.YieldForTimedWait#main");
                }
                for (long seed = 0; seed < 3; seed++) {
                    Outcome o = s.run(seed == 0 ? Oracle.usual() : Oracle.random(seed, 0.3));
                    assertEquals("done", o.label(), how + " " + wait + " seed " + seed);
                    assertTrue(o.virtualNanos() >= wait, how + " " + wait + ": " + o.virtualNanos());
                }
            }
        }
    }

    /**
     * A busy loop, one whose own state moves on (here, a count it reads), is working, and time never passes for it:
     * a livelock.
     */
    @Test
    void aBusyLoopNotSaidToWaitNeverLetsTimePass() {
        // Under 2026-12-minimal: 2026-12-typical's busyTime lets time pass while a thread computes, which is what this rules out.
        Outcome o = Scenario.main(examples.timing.YieldForTimedWait.class, "work", "1").edition(Edition.E2026_12_MINIMAL).strictStalls().run(Oracle.usual());
        assertEquals(Outcome.Kind.STEP_LIMIT, o.kind(), o.label());
        // Recovered (the default): it finishes, and says on what assumption.
        Outcome recovered = Scenario.main(examples.timing.YieldForTimedWait.class, "work", "1").edition(Edition.E2026_12_MINIMAL).run(Oracle.usual());
        assertEquals("done [assumed spin: examples.timing.YieldForTimedWait#main[1]]", recovered.label());
    }

    /**
     * A bare spin that keeps a count for its own sake ({@code spins++}, read by nothing) comes round to where it was
     * each time but for the count: a loop that only looks, so time passes for it, as for one with a hint. (It was a
     * step limit, when any local the loop stored to made it working.)
     */
    @Test
    void aBareSpinnerThatOnlyCountsLetsTimePass() {
        Outcome o = Scenario.main(examples.timing.YieldForTimedWait.class, "busy", "1").run(Oracle.usual());
        assertEquals("done", o.label(), o.kind().toString());
    }
}

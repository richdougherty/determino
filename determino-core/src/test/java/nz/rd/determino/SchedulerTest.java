package nz.rd.determino;

import java.time.Duration;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import examples.classic.PingPongStarves;
import examples.classic.SpinHandoff;
import examples.classic.Window;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * Search strategies. {@link Oracle#pct} is PCT over agents, {@link Oracle#pctClassic} PCT over threads alone. A run has
 * one seed, the oracle's.
 */
class SchedulerTest {
    private static Scenario window() {
        return Scenario.of(Window.class, "scenario", "x");
    }

    @Test
    void pctFindsABugThatNeedsALongUninterruptedRun() {
        for (int seed = 0; seed < 300; seed++) {
            Outcome o = window().run(Oracle.pct(seed, 2, 10));
            if (!o.label().equals("seen=0")) {
                assertEquals("seen=1", o.label());
                assertEquals(o.label(), window().replay(o.schedule()).label());
                return;
            }
        }
        fail("PCT never found Window's bug in 300 runs");
    }

    @Test
    void pctClassicFindsItToo() {
        for (int seed = 0; seed < 300; seed++) {
            Outcome o = window().run(Oracle.pctClassic(seed, 2, 10));
            if (o.label().equals("seen=1")) {
                assertEquals(o.label(), window().replay(o.schedule()).label());
                return;
            }
        }
        fail("pctClassic never found Window's bug in 300 runs");
    }

    @Test
    void aShortTimesliceHidesALongRunBug() {
        // Window's bug needs b to run some 20 steps uninterrupted: a timeslice of 5 ends every such run.
        for (int seed = 0; seed < 100; seed++) {
            assertEquals("seen=0", window().run(Oracle.pct(seed, 2, 10, 5)).label(), "seed " + seed);
        }
    }

    @Test
    void uniformRandomRarelyFindsALongRunBug() {
        // The soak tests' control, cheap enough here.
        for (int seed = 0; seed < 300; seed++) {
            assertEquals("seen=0", window().run(Oracle.random(seed, 0.3)).label(), "seed " + seed);
        }
    }

    @Test
    void pctRunsAreReproducible() {
        for (long seed = 0; seed < 5; seed++) {
            Outcome first = window().run(Oracle.pct(seed, 3, 20));
            Outcome again = window().run(Oracle.pct(seed, 3, 20));
            assertEquals(first.label(), again.label());
            assertEquals(first.schedule(), again.schedule());
        }
    }

    @Test
    void pctLetsASpinnerHandOverWithAHint() {
        for (long seed = 0; seed < 20; seed++) {
            Outcome o = Scenario.of(SpinHandoff.class, "scenario", "hint").run(Oracle.pct(seed, 3, 50));
            assertEquals("done", o.label(), "seed " + seed);
        }
    }

    @Test
    void pctLetsABareSpinnerHandOver() {
        for (long seed = 0; seed < 20; seed++) {
            Outcome o = Scenario.of(SpinHandoff.class, "scenario", "bare").timeLimit(Duration.ofSeconds(10)).run(Oracle.pct(seed, 3, 50));
            assertEquals("done", o.label(), "seed " + seed);
        }
    }

    @Test
    void pctGetsToAThreadBelowAPingPong() {
        // No change points (steps far beyond the run): the initial priorities hold, and the setter below the players
        // must still run.
        for (long seed = 0; seed < 6; seed++) {
            Outcome o = Scenario.of(PingPongStarves.class, "scenario").run(Oracle.pct(seed, 3, 1_000_000_000));
            assertTrue(o.label().contains("done"), "seed " + seed + ": " + o.label());
        }
    }
}

package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.ScriptPhases;
import java.util.concurrent.atomic.AtomicInteger;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * A script's phases: before its start ({@code startWhen}, {@code before}), its steps, where a thread is held from
 * the start or only from {@code holdFrom}, and {@code afterwards}. In the guest, main needs w's start-up; "bg" ticks
 * 20 times 1 ms apart, and w's start-up says how many ticks it waited for.
 */
class ScriptPhasesTest {
    private static final Script.Condition GO = Script.in("ScriptPhases.go");

    /** With {@code busyTime}: see {@link ScriptHoldTest}'s {@code held}; a held w counts as busy otherwise. */
    private static String run(Script script) {
        return run(Scenario.of(ScriptPhases.class, "scenario", "").busyTime(), script);
    }

    private static String run(Scenario s, Script script) {
        Outcome o = s.run(script);
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label() + " " + script.log());
        return o.label();
    }

    @Test
    void aThreadNamedInALaterStepIsHeldFromTheStartByDefault() {
        String out = run(new Script().runUntil("main", GO).runToEnd("main").runToEnd("w"));
        assertTrue(out.startsWith("w-startup@20 "), out);
    }

    @Test
    void aThreadNamedInALaterStepIsHeldFromTheStartWithTheDefaultClock() {
        String out = run(Scenario.of(ScriptPhases.class, "scenario", ""), new Script().runUntil("main", GO).runToEnd("main").runToEnd("w"));
        assertTrue(out.startsWith("w-startup@20 "), out);
    }

    private static final Script.Condition WINDOW = Script.in("ScriptPhases.window");

    private static int startupTicks(String out) {
        return Integer.parseInt(out.substring("w-startup@".length(), out.indexOf(' ')));
    }

    @Test
    void holdFromLetsAThreadStartUpFreely() {
        String out = run(new Script().holdFrom("w", WINDOW).runUntil("main", GO).runToEnd("main").runToEnd("w"));
        assertTrue(startupTicks(out) < 5, out);
    }

    @Test
    void startWhenRunsEverythingUnheldUntilTheStart() {
        Script script = new Script().startWhen("w", WINDOW).runToEnd("main").runToEnd("w");
        String out = run(script);
        assertTrue(startupTicks(out) < 5, out);
        assertEquals("started: w reached in ScriptPhases.window", script.log().get(0), script.log().toString());
        script.assertFinished();
    }

    @Test
    void beforeTheStartAnotherOracleDecides() {
        AtomicInteger before = new AtomicInteger();
        Oracle rnd = Oracle.random(1, 0.3);
        Script script = new Script().startWhen("w", Script.in("ScriptPhases.startup")).before(new Oracle() {
            @Override
            public int next(Choice.Next c) {
                before.incrementAndGet();
                return rnd.next(c);
            }

            @Override
            public int resolve(Choice.Resolve c) {
                return rnd.resolve(c);
            }
        }).runUntil("main", GO);
        run(script);
        assertTrue(before.get() > 0, script.log().toString());
    }

    @Test
    void afterwardsMakesTheDecisionsOnceTheStepsAreDone() {
        AtomicInteger after = new AtomicInteger();
        Oracle rnd = Oracle.random(2, 0.3);
        Script script = new Script().runUntil("main", GO).afterwards(new Oracle() {
            @Override
            public int next(Choice.Next c) {
                after.incrementAndGet();
                return rnd.next(c);
            }

            @Override
            public int resolve(Choice.Resolve c) {
                return rnd.resolve(c);
            }
        });
        run(script);
        script.assertFinished();
        assertTrue(after.get() > 0, after + " " + script.log());
    }

    @Test
    void aLoneThreadIsSeenGettingThereWithoutAWatchOption() {
        // main calls go() before it starts any other thread: no choice is made there, and the script sees it anyway.
        // Seen, not decided: the schedule is the usual one's.
        Script script = new Script().runUntil("main", GO);
        Scenario lone = Scenario.of(ScriptPhases.class, "lone", "");
        Outcome o = lone.run(script);
        script.assertFinished();
        assertTrue(script.log().get(0).startsWith("main passed in ScriptPhases.go while nothing else could run"), script.log().toString());
        assertEquals(lone.run(Oracle.usual()).schedule(), o.schedule());
    }
}

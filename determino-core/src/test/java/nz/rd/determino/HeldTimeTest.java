package nz.rd.determino;

import java.time.Duration;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.HeldTime;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Time passes while a script holds every thread that could run, as if they were preempted (the clock is an agent no
 * step holds), up to {@code maxHeldTime}; a step not reached within {@code maxStepTime} ends the run naming it.
 */
class HeldTimeTest {
    /** In pollForHeld's lambda for h, whichever number javac gave it. */
    private static final Script.Condition IN_H = v -> v.site() != null && v.site().startsWith("HeldTime.lambda$pollForHeld$");

    private static boolean logged(Script script, String prefix) {
        return script.log().stream().anyMatch(l -> l.startsWith(prefix));
    }

    @Test
    void timePassesForASleeperWhileAnotherThreadIsHeld() {
        // h is held before its first write; s sleeps 1 s, then adds 10 to what it sees; then h writes.
        Script script = new Script()
                .runUntil("h", Script.at("HeldTime.lambda$sleepWhileHeld$0"))
                .runUntilEnded("s")
                .runToEnd("h")
                .runToEnd("main");
        Outcome o = Scenario.of(HeldTime.class, "sleepWhileHeld").run(script);
        assertEquals("x=2", o.label(), script.log().toString());
        assertTrue(logged(script, "time passed while every thread that could run was held"), script.log().toString());
        script.assertFinished();
    }

    @Test
    void aThreadHeldForEverIsWaitedForUntilTimeRunsOut() {
        // w waits for h, which the script holds until w is done. With no held-time limit, time passes for w until
        // the scenario's limit.
        Script script = new Script()
                .runUntil("h", IN_H)
                .runUntilEnded("w")
                .runToEnd("h")
                .runToEnd("main");
        Outcome o = Scenario.of(HeldTime.class, "pollForHeld").timeLimit(Duration.ofSeconds(10)).run(script);
        assertEquals(Outcome.Kind.TIME_LIMIT, o.kind(), o.label());
        assertTrue(logged(script, "time passed while every thread that could run was held"), script.log().toString());
    }

    @Test
    void timePassesWhileTheThreadThatStartsTheAwaitedOneIsHeld() {
        // The script waits for c, which p (held, as a later step) starts, while main sleeps 1 s: time passes while p
        // is held, so main wakes first and sees x=0.
        Script script = new Script().runUntil("c", v -> true).runToEnd("p").runToEnd("main");
        Outcome o = Scenario.of(HeldTime.class, "startedByHeld").run(script);
        assertEquals("x=0", o.label(), script.log().toString());
        assertTrue(logged(script, "time passed while every thread that could run was held"), script.log().toString());
    }

    /** What the run chose, without the words that say why. */
    private static java.util.List<String> choices(Outcome o) {
        return o.schedule().departures().stream().map(d -> d.key() + " " + d.value()).toList();
    }

    private static Script busyThenHeld() {
        return new Script().runUntil("h", Script.about("read")).runToEnd("busy").runToEnd("h");
    }

    /** A thread is held for as long as the script needs, if it says so; else it runs once the others have had 20,000 steps. */
    @Test
    @Tag("reproducer")
    void aHeldThreadWaitsAsManyOfTheOthersStepsAsTheScriptSays() {
        Scenario s = Scenario.of(HeldTime.class, "busyWhileHeld");
        Script usual = busyThenHeld();
        String early = s.run(usual).label();
        assertTrue(logged(usual, "held thread h took a step"), usual.log().toString());
        Script patient = busyThenHeld().maxHeldSteps(200_000);
        Outcome o = s.run(patient);
        patient.assertFinished();
        assertTrue(o.label().startsWith("h saw 100000, the bystander "), o.label() + " " + patient.log());
        assertFalse(o.label().equals(early), early);
        // Another thread, which nobody holds, still has its turn after 20,000; and the run replays from its schedule.
        assertFalse(o.label().endsWith("bystander 100000"), o.label());
        Outcome again = s.run(Oracle.replay(o.schedule(), false));
        assertEquals(o.label(), again.label());
        assertEquals(o.steps(), again.steps());
        assertEquals(choices(o), choices(again));
        assertThrows(IllegalArgumentException.class, () -> new Script().maxHeldSteps(100));
    }

    @Test
    void aStepThatCanNeverBeReachedIsNamed() {
        // t ends without reaching the condition while main keeps virtual time moving.
        Script script = new Script()
                .runUntil("t", Script.at("Nowhere.never"))
                .runToEnd("main");
        Outcome o = Scenario.of(HeldTime.class, "tickForever").timeLimit(Duration.ofSeconds(30)).run(script);
        assertEquals(Outcome.Kind.TIME_LIMIT, o.kind(), o.label());
        AssertionError e = assertThrows(AssertionError.class, script::assertFinished);
        assertTrue(e.getMessage().contains("at Nowhere.never"), e.getMessage());
    }

    @Test
    void aHeldTimeLimitLetsTheHeldThreadRun() {
        // w waits for h, which the script holds until w is done: only the limit breaks the cycle.
        Script script = new Script()
                .runUntil("h", IN_H)
                .runUntilEnded("w")
                .runToEnd("h")
                .runToEnd("main")
                .maxHeldTime(java.time.Duration.ofSeconds(2));
        Outcome o = Scenario.of(HeldTime.class, "pollForHeld").timeLimit(Duration.ofSeconds(10)).run(script);
        assertEquals("x=5", o.label(), script.log().toString());
        assertTrue(logged(script, "stopped holding: held time limit reached after 2000 ms"), script.log().toString());
        assertTrue(logged(script, "had to run held thread h"), script.log().toString());
    }

    @Test
    void aStepThatNeverMatchesSaysWhyWhenTheHeldTimeLimitIsReached() {
        // w is waited for at a site it never reaches (as with a line that has no scheduling point) while h is held.
        Script script = new Script()
                .runUntil("h", IN_H)
                .runUntil("w", Script.at("HeldTime.nowhere:1"))
                .runToEnd("h")
                .runToEnd("main")
                .maxHeldTime(java.time.Duration.ofSeconds(2));
        Scenario.of(HeldTime.class, "pollForHeld").timeLimit(Duration.ofSeconds(10)).run(script);
        assertTrue(script.log().stream().anyMatch(l -> l.startsWith("stopped holding: held time limit reached after 2000 ms")
                && l.contains("waiting for step \"w until at HeldTime.nowhere:1\"") && l.contains("no scheduling point")),
                script.log().toString());
    }

    @Test
    void zeroHeldTimeRunsTheHeldThreadThatStartsTheAwaitedOne() {
        // As timePassesWhileTheThreadThatStartsTheAwaitedOneIsHeld, but with no held time p runs and starts c.
        Script zero = new Script().runUntil("c", v -> true).runToEnd("p").runToEnd("main").maxHeldTime(java.time.Duration.ZERO);
        Outcome o = Scenario.of(HeldTime.class, "startedByHeld").run(zero);
        assertEquals("x=7", o.label(), zero.log().toString());
        assertTrue(!logged(zero, "time passed while every thread that could run was held"), zero.log().toString());
    }

    @Test
    void aStepThatCanNeverBeReachedEndsTheRunNamingIt() {
        // t ends without reaching the condition while main keeps virtual time moving.
        Script script = new Script()
                .runUntil("t", Script.at("Nowhere.never"))
                .runToEnd("main")
                .maxStepTime(java.time.Duration.ofSeconds(30));
        Outcome o = Scenario.of(HeldTime.class, "tickForever").run(script);
        assertEquals(Outcome.Kind.DIVERGED, o.kind(), o.label());
        assertTrue(o.detail().startsWith("script stuck at step \"t until at Nowhere.never\" for 3"), o.detail());
        assertTrue(o.detail().contains("t ran, but has not got there"), o.detail());
    }
}

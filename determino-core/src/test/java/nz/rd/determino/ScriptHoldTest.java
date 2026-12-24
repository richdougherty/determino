package nz.rd.determino;

import java.time.Duration;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.AtomicSite;
import examples.BlockedNotEnded;
import examples.BlockedOnHeldLock;
import examples.EndedThenHeld;
import examples.HeldAtStart;
import examples.SpinVsTimedJoin;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A thread held at a site stays there while the step's thread sleeps (found with Jetty). A first step
 * {@code runUntil("P", SITE)} runs P alone to the site, and it is held there from then on. {@link Script#under} matches a
 * method anywhere on the thread's stack.
 */
@Tag("reproducer")
class ScriptHoldTest {
    private static final Script.Condition SITE = Script.in("HeldAtStart.site");
    private static final Script.Condition R_DONE = Script.in("HeldAtStart.rDone");

    private static String run(Scenario s, Script script) {
        Outcome o = s.run(script);
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label() + " " + script.log());
        return o.label() + " " + script.log();
    }

    /**
     * With {@code busyTime}: by default time passes only when nothing can step, and a thread the script
     * holds counts as one that can (Engine.Clock's {@code somethingElseCanStep}), so P is the only agent enabled while R
     * sleeps, runs without a choice, and passes its site: R saw 3.
     */
    private static String held(Script script) {
        return run(Scenario.of(HeldAtStart.class, "run").busyTime(), script);
    }

    @Test
    void aThreadHeldAtItsSiteStaysThereByDefault() {
        String out = run(Scenario.of(HeldAtStart.class, "run"), new Script().runUntil("P", SITE).runUntil("R", R_DONE).runToEnd("P"));
        assertTrue(out.startsWith("R saw 1 "), out);
    }

    @Test
    void aThreadHeldAtItsSiteStaysThereWhileTheStepsThreadSleeps() {
        String out = held(new Script().runUntil("P", SITE).runUntil("R", R_DONE).runToEnd("P"));
        assertTrue(out.startsWith("R saw 1 "), out);
    }

    private static String blocked(Script script) {
        return run(Scenario.of(BlockedNotEnded.class, "run").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY), script);
    }

    @Test
    void runToEndSaysWhenTheThreadOnlyBlocked() {
        String out = blocked(new Script().runToEnd("W").runToEnd("M"));
        assertTrue(out.startsWith("M saw W done: false ") && out.contains("W ran until it blocked") && out.contains("not to the end"), out);
    }

    @Test
    void runUntilEndedWaitsForTheEnd() {
        String out = blocked(new Script().runUntilEnded("W").runToEnd("M"));
        assertTrue(out.startsWith("M saw W done: true ") && out.contains("W ran to the end"), out);
    }

    @Test
    void aStepWhoseThreadEndedDoesNotLetTimePassWithTheNextOneHeld() {
        Script script = new Script().runUntil("S", Script.under("EndedThenHeld.site")).runUntilEnded("A").runUntilEnded("S");
        String out = run(Scenario.of(EndedThenHeld.class, "run"), script);
        assertTrue(out.startsWith("S went on after 0 ms "), out);
        assertTrue(!script.log().toString().contains("time passed while"), script.log().toString());
    }

    @Test
    void aThreadInJoinIsSeenInThreadJoin() {
        // A thread about to join has the hook's frame on its stack, not java.lang.Thread.join (the call is
        // rewritten), and the op says what it is about to do.
        Script script = new Script().runUntil("main", Script.about("join")).runUntilEnded("R").runUntilEnded("P");
        held(script);
        script.assertFinished();
    }

    @Test
    void underMatchesAnyDepthAndCombines() {
        // P's site() is called from its lambda: under sees both frames; in() only the innermost.
        Script script = new Script().runUntil("P", Script.under("HeldAtStart.site").and(Script.under("HeldAtStart.lambda$run$1")))
                .runUntil("R", Script.under("HeldAtStart.rDone")).runToEnd("P");
        String out = held(script);
        assertTrue(out.startsWith("R saw 1 ") && out.contains("P is under HeldAtStart.site and under HeldAtStart.lambda$run$1"), out);
    }

    @Test
    void runToEndSeesItsThreadBlockWhenTheOthersThenRunAlone() {
        for (String mode : new String[] {"sleep", "wait"}) {
            Script script = new Script()
                    .runUntil("T", Script.under("BlockedOnHeldLock.before"))
                    .runUntil("main", Script.under("BlockedOnHeldLock.inside"))
                    .runToEnd("T")
                    .runUntil("main", Script.under("BlockedOnHeldLock.mark"))
                    .runToEnd("T");
            run(Scenario.of(BlockedOnHeldLock.class, "run", mode).busyTime(), script);
            script.assertFinished();
            assertTrue(script.log().toString().contains("T ran until it blocked"), mode + ": " + script.log());
        }
    }

    @Test
    void afterTheStepsASpinnerWithAPauseDoesNotStarveAThreadWhoseTimedWaitEnded() {
        for (String how : new String[] {"spinWait", "yield"}) {
            Script script = new Script().runUntil("main", Script.about("join"));
            Outcome o = Scenario.of(SpinVsTimedJoin.class, "run", how, 2000L).run(script);
            assertEquals("R still spinning after 2000 ms", o.label(), how + ": " + script.log());
        }
    }

    /** A bare spin is a pause now: a loop that only looks, twice, at the same things (it was a step limit). */
    @Test
    void afterTheStepsABareSpinnerDoesNotStarveAThreadWhoseTimedWaitEnded() {
        Script script = new Script().runUntil("main", Script.about("join"));
        Outcome o = Scenario.of(SpinVsTimedJoin.class, "run", "busy", 2000L).timeLimit(Duration.ofSeconds(10)).run(script);
        assertEquals("R still spinning after 2000 ms", o.label(), script.log().toString());
    }

    @Test
    void assertFinishedFailsWhenTheStepNeverCame() {
        Script script = new Script().runUntil("P", Script.under("HeldAtStart.nowhere")).runToEnd("R");
        Scenario.of(HeldAtStart.class, "run").run(script);
        AssertionError e = org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, script::assertFinished);
        assertTrue(e.getMessage().contains("did not finish"), e.getMessage());
        assertFalse(e.getMessage().contains("the run ended"), "a run that ended well: " + e.getMessage());
    }

    /** It said "script did not finish; reached []" alone, whatever had ended the run. */
    @Test
    void assertFinishedSaysHowARunThatEndedBadlyEnded() {
        Script script = new Script().runUntil("worker", Script.under("ClearsItsThread.nowhere"));
        Outcome o = Scenario.of(examples.threads.ClearsItsThread.class, "clearsItsName").run(script);
        assertEquals(Outcome.Kind.UNSUPPORTED, o.kind());
        AssertionError e = org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, script::assertFinished);
        assertTrue(e.getMessage().contains("; the run ended UNSUPPORTED(sun.misc.Unsafe.putObject"), e.getMessage());
    }

    @Test
    void anAtomicCallIsMatchedByWhatItIsAbout() {
        // The op names the call, so a condition on what it is about matches the rewritten call.
        Script script = new Script().runUntil("P", Script.about("AtomicInteger.incrementAndGet"))
                .runUntil("R", Script.in("AtomicSite.rDone")).runToEnd("P");
        String out = run(Scenario.of(AtomicSite.class, "run").treat(Treatment.UNDER_TEST, "java.util.concurrent.*", "java.util.concurrent.locks.*"), script);
        assertTrue(out.startsWith("R saw -1 "), out);
        script.assertFinished();
    }

    /** A last step to a thread's end was taken as done once the thread had stepped, though the run ended with it blocked. */
    @Test
    void aThreadThatNeverEndsLeavesTheScriptUnfinished() {
        Script script = new Script().runUntilEnded("first");
        Outcome o = Scenario.main(examples.Deadlock.class).run(script);
        assertEquals(Outcome.Kind.DEADLOCK, o.kind(), o + " " + script.log());
        assertTrue(org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, script::assertFinished).getMessage().contains("stuck at"));
    }
}

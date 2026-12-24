package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.threads.LeftWaiting;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What a run ends as when the test has returned and threads of its are left. */
class LeftWaitingTest {
    /** As under JUnit, which doesn't wait for a test's threads. */
    @ParameterizedTest
    @ValueSource(strings = {"pool", "shared", "scheduled", "forkJoin", "timer", "server", "periodic", "logged", "systemLogged", "loggedPeriodic", "starved", "taker", "latch", "waiter", "poller", "wantsALockForGood"})
    @Tag("reproducer")
    void aTestThatLeavesThreadsWaitingHasFinished(String program) {
        Outcome o = Scenario.of(LeftWaiting.class, program).run(Oracle.usual());
        assertEquals("FINISHED x", o.toString());
        assertTrue(o.steps() < 10_000, "steps " + o.steps());
    }

    /** Its shutdown hooks run all the same, after whatever work was still to do, as when a test runner exits. */
    @Test
    @Tag("reproducer")
    void theHooksOfATestThatLeavesIdleThreadsRun() {
        assertEquals(
                "FINISHED hook x", Scenario.of(LeftWaiting.class, "hook").run(Oracle.usual()).toString());
        assertEquals("FINISHED hook x", Scenario.of(LeftWaiting.class, "hookStarved").run(Oracle.usual()).toString());
        Scenario work = Scenario.of(LeftWaiting.class, "hookAfterWork");
        for (int seed = 0; seed < 20; seed++) {
            assertEquals("FINISHED worked hook x", work.run(Oracle.random(seed, 0.2)).toString(), "seed " + seed);
        }
    }

    /** Timers that go off within a minute of the run's time still do. */
    @Test
    void aTaskSoonAfterTheTestStillRuns() {
        Outcome o = Scenario.of(LeftWaiting.class, "late").run(Oracle.usual());
        assertEquals(Outcome.Kind.EXITED, o.kind(), o::toString);
    }

    @ParameterizedTest
    @ValueSource(strings = {"locked", "joinsUnderALock", "initialising", "mainJoins", "hookAndMainStuck", "hookStuck"})
    @Tag("reproducer")
    void aCircleOrAStuckTestIsStillADeadlock(String program) {
        Outcome o = Scenario.of(LeftWaiting.class, program).run(Oracle.usual());
        assertEquals(Outcome.Kind.DEADLOCK, o.kind(), o::toString);
    }

    /** Threads that are stuck in a way that can't be told from idle waiting: a test that waits for them is stuck too. */
    @ParameterizedTest
    @ValueSource(strings = {"crossedLatches", "crossedReaders"})
    void aTestThatJoinsItsThreadsSeesThemStuck(String program) {
        Outcome joined = Scenario.of(LeftWaiting.class, program, true).run(Oracle.usual());
        assertEquals(Outcome.Kind.DEADLOCK, joined.kind(), joined::toString);
        assertEquals("FINISHED x", Scenario.of(LeftWaiting.class, program, false).run(Oracle.usual()).toString());
    }

    /** Whatever holds the locks: the JDK's own, unstepped, or the copies. */
    @ParameterizedTest
    @EnumSource(Edition.class)
    void aCircleIsFoundInEveryEdition(Edition edition) {
        for (String program : new String[] {"locked", "joinsUnderALock"}) {
            Outcome o = Scenario.of(LeftWaiting.class, program).edition(edition).run(Oracle.usual());
            assertEquals(Outcome.Kind.DEADLOCK, o.kind(), () -> program + " " + o);
        }
    }

    /** A JVM whose main has returned goes on for as long as such a thread is there: it never ends. */
    @Test
    void aProgramThatLeavesIdleThreadsNeverEnds() {
        Outcome o = Scenario.main(LeftWaiting.class).run(Oracle.usual());
        assertEquals(Outcome.Kind.DEADLOCK, o.kind(), o::toString);
    }
}

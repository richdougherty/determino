package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A thread that blocks outside the run's control. The run ends {@code LOST_CONTROL} once a thread is blocked for
 * real, naming where; JDK concurrency used from outside the sandbox is refused by name, {@code UNSUPPORTED}, before it
 * can block. A real monitor held across a switch is harmless: its program finishes.
 */
class StallsTest {
    private static Outcome run(Class<?> c, String method) {
        long t = System.nanoTime();
        Outcome o = Scenario.of(c, method).run(Oracle.usual());
        assertTrue(System.nanoTime() - t < 20_000_000_000L, "took " + (System.nanoTime() - t) / 1_000_000 + " ms");
        return o;
    }

    /**
     * A class of the host's, whose monitor is the JVM's: StringBuffer (was Vector with java.util outside, a setting
     * that is gone).
     */
    private static Outcome realMonitorOutside() {
        return run(examples.HostMonitorStall.class, "realMonitor");
    }

    @Test
    void aDeadlockThroughARealMonitorEndsTheRunNamingTheMonitor() {
        Outcome o = realMonitorOutside();
        assertEquals(Outcome.Kind.LOST_CONTROL, o.kind(), o.label());
        assertTrue(o.detail().contains("BLOCKED") && o.detail().contains("java.lang.StringBuffer"), o.detail());
    }

    @Test
    void aDeadlockThroughARealMonitorNamesTheHolder() {
        Outcome o = realMonitorOutside();
        assertTrue(o.detail().contains("holder"), o.detail());
    }

    /** The monitor's identity hash is the host's, and new in each run: named with it, the stall was an outcome a run. */
    @Test
    @Tag("reproducer")
    void aStallOnARealMonitorIsOneOutcomeOfASearch() {
        SearchResult r = Scenario.of(examples.HostMonitorStall.class, "realMonitor")
                .explore(1, Reduction.NEEDED_DEPARTURES);
        assertEquals(1, r.outcomes().size(), r.outcomes().keySet().toString());
        assertTrue(r.runs() > 1, r.runs() + " runs");
    }

    /** Which worker of the host's pool takes the program's task is the host's chance, and no part of the outcome. */
    @Test
    @Tag("reproducer")
    void codeOnAThreadOfAHostPoolIsOneOutcomeWhicheverThreadRanIt() {
        java.util.Set<String> labels = new java.util.TreeSet<>();
        for (int i = 0; i < 8; i++) {
            labels.add(run(examples.env.Outside.class, "hostPool").label());
        }
        assertEquals(1, labels.size(), labels.toString());
        assertTrue(labels.toString().contains("\"ForkJoinPool.commonPool-worker-N\""), labels.toString());
    }

    /**
     * With java.util inside (the default), Collections.addAll and Vector are copies, whose monitors are the run's
     * (CopyBlocking): main waits for holder in the schedule, and the run finishes.
     */
    @Test
    void aCopysMonitorTakenOnTheProgramsBehalfIsTheRuns() {
        assertEquals("true", run(examples.Stalling.class, "realMonitor").label());
    }

    @Test
    void aRealMonitorHeldAcrossASwitchThatNobodyElseNeedsIsFine() {
        assertEquals("ok", run(examples.Stalling.class, "realMonitorHeldAtASwitch").label());
    }

    @Test
    void anUntimedWaitInsideTheJdkIsRefusedByName() {
        // The JDK's latch, left outside, is refused by name before it can wait.
        Outcome o = JdkGroups.outside(Scenario.of(examples.Unsupported.class, "blockInsideJdk")).run(Oracle.usual());
        assertEquals(Outcome.Kind.UNSUPPORTED, o.kind(), o.label());
        assertTrue(o.detail().contains("CountDownLatch") && o.detail().contains("treat(Treatment.UNDER_TEST, \""), o.detail());
    }

    @Test
    void aRealSleepInsideTheJdkEndsTheRunNamingWhere() {
        Outcome o = run(examples.Stalling.class, "realSleepInTheJdk");
        assertEquals(Outcome.Kind.LOST_CONTROL, o.kind(), o.label());
        assertTrue(o.detail().contains("Thread.sleep") && o.detail().contains("examples.Stalling.realSleepInTheJdk"), o.detail());
    }

    @Test
    void aTimeUnitSleepIsTheRunsOwnSleep() {
        // TimeUnit is left outside unless java.util.concurrent.* is UNDER_TEST, but its sleep is Thread.sleep's: the run's, in its time.
        Outcome o = run(examples.Stalling.class, "repeatedRealSleeps");
        assertEquals("slept", o.label(), o.detail());
    }
}

package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.LoggerStart;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.internal.engine.SystemProperties;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.SearchResult;
import nz.rd.determino.run.Stepper;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@code System.getLogger} puts off starting {@code java.util.logging} ({@code LoggingStart}), and no program can tell: each here
 * does the same as with it started at once and stepped, as a JVM starts it.
 */
class LoggerStartTest {
    private interface Run<T> {
        T run();
    }

    /** With logging started at once and stepped. */
    private static <T> T started(Run<T> r) {
        System.setProperty(SystemProperties.INTERNAL_STEPPED_LOGGING_START, "true");
        try {
            return r.run();
        } finally {
            System.clearProperty(SystemProperties.INTERNAL_STEPPED_LOGGING_START);
        }
    }

    private static Outcome run(String method, Oracle oracle) {
        return Scenario.of(LoggerStart.class, method).run(oracle);
    }

    private static String shows(Outcome o) {
        return o.label() + " " + o.output();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "unused", "belowTheLevel", "messages", "changedAfterwards", "changedBefore", "ownManager", "names", "levels", "threads"
            })
    void aProgramSeesTheSame(String method) {
        String eager = started(() -> shows(run(method, Oracle.usual())));
        assertEquals(eager, shows(run(method, Oracle.usual())));
        assertTrue(!eager.contains("THREW"), eager);
    }

    /** What the programs show, so that two that fail alike don't pass for the same. */
    @Test
    void whatTheyShow() {
        assertEquals("lib -ALL -TRACE -DEBUG +INFO +WARNING +ERROR +OFF", run("belowTheLevel", Oracle.usual()).label());
        assertTrue(shows(run("changedAfterwards", Oracle.usual())).contains("WARNING as it was"));
        assertEquals(List.of("SEVERE high enough"), run("changedBefore", Oracle.usual()).output());
        assertEquals(List.of("the program's manager", "after getLogger"), run("ownManager", Oracle.usual()).output());
        assertEquals("[, a, b.c, global]", run("names", Oracle.usual()).label());
    }

    @ParameterizedTest
    @ValueSource(strings = {"threads", "messageFromAHook", "messageFromADaemon", "twoStarters", "ordersThoseWhoGetOne"})
    void theSameOutcomesUnderManySchedules(String method) {
        assertEquals(started(() -> outcomes(method)), outcomes(method));
    }

    /** Logging's own hook may close the handlers first: the message is lost, as on a JVM. */
    @Test
    void aMessageFromAHookMayBeLost() {
        assertEquals(2, outcomes("messageFromAHook").size(), outcomes("messageFromAHook").toString());
        assertEquals(2, outcomes("messageFromADaemon").size(), outcomes("messageFromADaemon").toString());
    }

    private static Set<String> outcomes(String method) {
        Set<String> seen = new TreeSet<>();
        for (long seed = 0; seed < 300; seed++) {
            seen.add(shows(run(method, seed % 2 == 0 ? Oracle.random(seed, 0.1) : Oracle.random(seed, 0.01))));
        }
        return seen;
    }

    /** It was some 900 steps, and ten times the rest of the run. */
    @Tag("reproducer")
    @Test
    void aLoggerNeverUsedCostsAStep() {
        assertTrue(run("unused", Oracle.usual()).steps() <= run("noLogger", Oracle.usual()).steps() + 5);
        assertTrue(started(() -> run("unused", Oracle.usual())).steps() > 500);
    }

    /** Its locks were places to switch: another thread got in while it was half started. */
    @Tag("reproducer")
    @Test
    void nobodyRunsInTheMiddleOfTheStart() {
        boolean starting = false;
        int steps = 0;
        try (Stepper run = Scenario.of(LoggerStart.class, "names").startAtEveryStep()) {
            for (Stepper.Stop s = run.pending(); s != null; s = run.next()) {
                if (s instanceof Stepper.Stop.Step step) {
                    String what = step.agent().step();
                    assertTrue(!what.contains("KnownLevel"), what);
                    starting |= what.startsWith("start logging");
                    steps++;
                }
            }
        }
        assertTrue(starting);
        assertTrue(steps < 400, steps + " steps: listing the names is stepped, starting isn't");
    }

    @Test
    void underTestItIsStepped() {
        Outcome o = Scenario.of(LoggerStart.class, "unused").treat(Treatment.UNDER_TEST, "java.util.logging.*").run(Oracle.usual());
        assertTrue(o.steps() > 500, o.steps() + " steps");
    }

    @Tag("reproducer")
    @Test
    void gettingALoggerOrdersWhatCameBefore() {
        SearchResult r = Scenario.of(LoggerStart.class, "ordersThoseWhoGetOne").memoryModel(MemoryModel.JMM).search().bound(3).run();
        assertTrue(r.complete());
        assertEquals(Set.of("got 1", "not yet"), r.outcomes().keySet());
    }

    @Test
    void whicheverThreadStartsIt() {
        SearchResult r = Scenario.of(LoggerStart.class, "twoStarters").search().bound(2).maxRuns(TestDepth.maxRuns(5_000)).run();
        assertTrue(TestDepth.smoke() || r.outcomes().keySet().equals(Set.of("debug false then true", "debug true then true")), r.outcomes().toString());
    }

    /**
     * The logging's own calls into the JDK's concurrent collections and locks are steps, or a search doesn't know that two
     * threads meet there. Was: one run, one outcome, and the search said it was complete.
     */
    @Tag("reproducer")
    @Test
    void aSearchSeesThreadsMeetInWhatTheLoggingKeeps() {
        for (MemoryModel m : java.util.List.of(MemoryModel.SEQUENTIAL, MemoryModel.X86_64)) {
            SearchResult r = Scenario.of(LoggerStart.class, "lookedUpAsItIsMade")
                    .edition(Edition.E2026_12_MINIMAL)
                    .memoryModel(m)
                    .search()
                    .bound(1)
                    .run();
            assertEquals(Set.of("there", "not there"), r.outcomes().keySet(), m.toString());
        }
    }

    /** As {@link #aSearchSeesThreadsMeetInWhatTheLoggingKeeps}, by an atomic of the logging's. Was: "1, 2" alone. */
    @Tag("reproducer")
    @Test
    void aSearchSeesThreadsMeetInTheCounterOfLogRecords() {
        SearchResult r = Scenario.of(LoggerStart.class, "recordsNumbered")
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(MemoryModel.SEQUENTIAL)
                .search()
                .bound(1)
                .run();
        assertEquals(Set.of("1, 2", "2, 1"), r.outcomes().keySet());
    }
}

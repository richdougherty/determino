package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import examples.trace.LateClose;
import java.util.List;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.trace.Trace;
import nz.rd.determino.trace.TraceEvent;
import org.junit.jupiter.api.Test;

/**
 * Notes, probes and {@code java.util.logging} records, recorded into a {@link Recording} as a {@link Trace}, and the
 * trace's checks over a run.
 */
class TracingTest {
    private static Scenario lateClose() {
        return Scenario.main(LateClose.class);
    }

    /** A probe on {@code Conn#close}, and the pool's log. */
    private static Scenario probed() {
        return lateClose().probe("examples.trace.LateClose$Conn#close").recordLogs();
    }

    /** A run of {@link #probed}, recorded into {@code rec} unless it's null. */
    private static Outcome run(long seed, Recording rec) {
        Scenario s = rec == null ? probed() : probed().recording(rec);
        Outcome o = s.run(Oracle.random(seed, 0.3));
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        return o;
    }

    private static Trace trace(long seed) {
        Recording rec = new Recording();
        run(seed, rec);
        return rec.trace();
    }

    /** "Never close a connection for its owner once that owner has released it." */
    private static void checkNoLateClose(Trace t) {
        t.assertNotAfter(e -> e.message().startsWith("released "),
                (released, e) -> e.message().equals("cancel closes " + released.args().get(0) + " for " + released.args().get(1))
                        || e.source().equals("probe") && e.message().endsWith(" on " + released.args().get(0))
                        && t.events().stream().anyMatch(c -> c.seq() < e.seq() && c.message().equals(
                                "cancel closes " + released.args().get(0) + " for " + released.args().get(1))),
                (released, e) -> false,
                "a connection closed for an owner that had already released it");
    }

    @Test
    void recordingDoesNotChangeTheRun() {
        for (long seed = 0; seed < 40; seed++) {
            Outcome plain = lateClose().run(Oracle.random(seed, 0.3));
            Outcome off = run(seed, null);
            Recording rec = new Recording();
            Outcome on = run(seed, rec);
            List<String> lines = new java.util.ArrayList<>();
            Outcome strings = probed().notes(lines::add).run(Oracle.random(seed, 0.3));
            for (Outcome o : List.of(off, on, strings)) {
                assertEquals(plain.schedule(), o.schedule(), "seed " + seed + ": probes or recording changed the schedule");
                assertEquals(plain.output(), o.output());
                assertEquals(plain.virtualNanos(), o.virtualNanos());
                assertEquals(plain.choices(), o.choices());
            }
            assertFalse(rec.trace().isEmpty());
            assertEquals(rec.trace().size(), lines.size());
        }
    }

    @Test
    void notesProbesAndLogsAreRecorded() {
        Trace t = trace(3);
        List<String> notes = t.from("note").messages();
        assertEquals("acquired Conn#1 by A", notes.get(0), t.render());
        assertTrue(notes.contains("released Conn#1 by A"), t.render());
        // Stable names: the same object has the same name all through the run.
        assertTrue(t.matching("Conn#1").size() >= 3, t.render());
        // Ordered, with virtual time and choice counts that never go backwards.
        for (int i = 1; i < t.size(); i++) {
            assertEquals(i, t.events().get(i).seq());
            assertTrue(t.events().get(i).choice() >= t.events().get(i - 1).choice());
            assertTrue(t.events().get(i).nanos() >= t.events().get(i - 1).nanos());
        }
        assertTrue(t.events().stream().allMatch(e -> e.thread().equals("A") || e.thread().equals("cancel") || e.thread().equals("main")),
                t.render());
        // A recording starts afresh with each run.
        Recording rec = new Recording();
        run(3, rec);
        run(3, rec);
        assertEquals(t, rec.trace());
    }

    @Test
    void aProbeRecordsTheReceiverAndTheGuestStack() {
        for (long seed = 0; seed < 40; seed++) {
            Trace probes = trace(seed).from("probe");
            if (probes.isEmpty()) {
                continue; // The canceller saw A done, or nothing yet, and didn't close.
            }
            TraceEvent hit = probes.events().get(0);
            assertTrue(hit.message().matches("LateClose\\$Conn#close on Conn#\\d"), hit.render());
            assertTrue(hit.stack().get(0).contains("LateClose$Conn.close"), hit.render());
            assertTrue(hit.stack().stream().anyMatch(f -> f.contains("LateClose.lambda$main$")), hit.render());
            assertTrue(hit.stack().stream().noneMatch(f -> f.startsWith("nz.rd.determino.")), hit.render());
            return;
        }
        fail("no seed in 40 closed a connection");
    }

    @Test
    void probesAreCheckedAndCostNothingUnlessRecording() {
        assertThrows(IllegalArgumentException.class, () -> lateClose().probe("examples.trace.LateClose$Conn"));
        assertThrows(IllegalArgumentException.class, () -> lateClose().probe("examples.trace.LateClose$Conn#"));
        Recording rec = new Recording();
        lateClose().probe("examples.trace.LateClose$Pool#*").recording(rec).run(Oracle.usual());
        assertTrue(rec.trace().from("probe").messages().containsAll(List.of("LateClose$Pool#<init>", "LateClose$Pool#acquire on Pool#1",
                "LateClose$Pool#release on Pool#1")), rec.trace().render());
        // Not recording, a probe records nothing and changes nothing.
        assertEquals(lateClose().run(Oracle.usual()).schedule(), lateClose().probe("examples.trace.LateClose$Pool#*").run(Oracle.usual()).schedule());
    }

    @Test
    void javaUtilLoggingIsCaptured() {
        for (long seed = 0; seed < 60; seed++) {
            Recording rec = new Recording();
            Outcome o = run(seed, rec);
            if (o.label().contains("FAILED")) {
                Trace pool = rec.trace().from("pool");
                assertTrue(pool.messages().contains("B's connection was closed under it"), rec.trace().render());
                // Not asked for, not recorded.
                Recording without = new Recording();
                lateClose().recording(without).run(Oracle.random(seed, 0.3));
                assertTrue(without.trace().from("pool").isEmpty(), without.trace().render());
                return;
            }
        }
        fail("no failing seed in 60");
    }

    /**
     * The workflow: search with recording off; replay the failing schedule with recording on; the replay fails the
     * same way, and a check over its trace says exactly what went wrong.
     */
    @Test
    void searchQuietlyThenReplayAFailureWithRecording() {
        for (long seed = 0; seed < 200; seed++) {
            Outcome quiet = lateClose().run(Oracle.random(seed, 0.3));
            assertEquals(Outcome.Kind.FINISHED, quiet.kind(), quiet.label());
            if (!quiet.label().contains("FAILED")) {
                if (seed < 20) {
                    checkNoLateClose(trace(seed)); // Passing runs pass the check too.
                }
                continue;
            }
            Recording rec = new Recording();
            Outcome replay = probed().recording(rec).replay(quiet.schedule());
            assertEquals(quiet.label(), replay.label());
            assertEquals(quiet.schedule(), replay.schedule());
            AssertionError e = assertThrows(AssertionError.class, () -> checkNoLateClose(rec.trace()));
            assertTrue(e.getMessage().contains("a connection closed for an owner that had already released it"), e.getMessage());
            assertTrue(e.getMessage().contains(">> "), e.getMessage());
            return;
        }
        fail("no failing seed in 200");
    }

    /** The search half of the workflow: a failing run is found with nothing recorded, and its schedule replays. */
    @Test
    void searchThenReplayAFailure() {
        boolean passed = false;
        for (int seed = 0; seed < 200; seed++) {
            Outcome o = lateClose().run(Oracle.random(seed, 0.3));
            assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
            if (o.label().contains("FAILED")) {
                Outcome replay = lateClose().replay(o.schedule());
                assertEquals(o.label(), replay.label());
                assertEquals(o.schedule(), replay.schedule());
                if (passed) {
                    return;
                }
            } else {
                passed = true;
            }
        }
        fail("no failing and passing seeds in 200");
    }

    @Test
    void threadGetStackTraceShowsTheGuestFrames() {
        Outcome o = Scenario.of(examples.StackOfCurrentThread.class, "scenario").run(Oracle.usual());
        assertEquals("getStackTrace inner scenario | 0", o.label());
    }

    @Test
    void anotherThreadsStackShowsWhereItIsStopped() {
        for (long seed = 0; seed < 3; seed++) {
            String v = Scenario.of(examples.OtherStacks.class, "run").run(Oracle.random(seed, 0.3)).label();
            assertTrue(v.matches(".*OtherStacks\\.waitHere.* \\| ended: 0"), v);
        }
    }
}

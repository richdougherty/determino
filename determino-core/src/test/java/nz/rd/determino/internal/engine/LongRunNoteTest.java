package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import nz.rd.determino.Scenario;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** A run that takes long says so once, on the host's side ({@link Watchdog#noteAfterNanos}). */
class LongRunNoteTest {
    /**
     * A loop that touches nothing shared takes a step in 1,024 turns, so the step limit is a billion turns away: two
     * minutes of silence, before. The note names the loop; the run is what it is without it.
     */
    @Test
    @Tag("reproducer")
    void aLongRunSaysWhereItIsAndGoesOn() {
        Scenario s = Scenario.of(examples.spin.Forever.class, "counts").stepLimit(10_000).strictStalls();
        Outcome quiet = s.run(Oracle.usual());
        long after = Watchdog.noteAfterNanos;
        PrintStream to = Watchdog.noteTo;
        ByteArrayOutputStream said = new ByteArrayOutputStream();
        Outcome noted;
        try {
            Watchdog.noteAfterNanos = 1;
            Watchdog.noteTo = new PrintStream(said, true, StandardCharsets.UTF_8);
            noted = s.run(Oracle.usual());
        } finally {
            Watchdog.noteAfterNanos = after;
            Watchdog.noteTo = to;
        }
        String text = said.toString(StandardCharsets.UTF_8);
        assertEquals(Outcome.Kind.STEP_LIMIT, noted.kind(), noted.toString());
        assertEquals(quiet.traceHash(), noted.traceHash());
        // Once a run, though the host looks every 100 ms: the run is made again for the report of its stall.
        assertTrue(text.lines().count() >= 1 && text.lines().count() <= 2, text);
        assertTrue(text.contains("of the 10000 steps it may take"), text);
        assertTrue(text.contains("thread \"main\" is at examples.spin.Forever.counts:"), text);
    }
}

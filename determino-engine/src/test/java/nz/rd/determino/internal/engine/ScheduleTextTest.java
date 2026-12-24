package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Schedule;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** A schedule's text, as written and as pasted back by a developer. */
@Tag("reproducer")
class ScheduleTextTest {

    @Test
    void aDescriptionMayFollowSpacesInsteadOfATab() {
        // A schedule pasted into a Java text block may have had its tab turned into spaces by an editor.
        Schedule tabbed = Schedule.parse("determino schedule 1\nt.0#2 -> t.1\t# t.1 (begin) goes before t.0 (write count)\n");
        Schedule spaced = Schedule.parse("determino schedule 1\nt.0#2 -> t.1    # t.1 (begin) goes before t.0 (write count)\n");
        assertEquals(tabbed, spaced);
        assertEquals("t.1 (begin) goes before t.0 (write count)", spaced.departures().get(0).description());
        assertEquals(tabbed.text(), Schedule.parse(tabbed.text()).text());
    }

    /**
     * A description follows four spaces, not a tab: the form the JUnit message shows and the CLI's one-line
     * {@code replay:} prints, which a terminal or an editor would turn a tab into anyway. A tab still reads.
     */
    @Test
    void theTextPutsSpacesNotATabBeforeADescription() {
        Schedule s = Schedule.parse("determino schedule 1\n"
                + "hold buffer of t.0 from t.0#2\t# held\n"
                + "t.0#2 -> t.1\t# t.1 (begin) goes before t.0 (write count)\n");
        assertEquals("determino schedule 1\n"
                + "hold buffer of t.0 from t.0#2    # held\n"
                + "t.0#2 -> t.1    # t.1 (begin) goes before t.0 (write count)\n", s.text());
        assertEquals(s, Schedule.parse(s.text()));
    }

    /** Whatever ends a line in a value (a string a program exchanged, say), its description stays on one line. */
    @Test
    void aDescriptionWithAnyLineEndReadsBack() {
        for (String end : java.util.List.of("\n", "\r\n", "\r", "\f", "\u000B", "\u0085", "\u2028", "\u2029")) {
            Schedule s = Schedule.parse("determino schedule 1\nt.0#2 -> t.1\n");
            Schedule.Departure d = s.departures().get(0);
            Schedule described = new Schedule(java.util.List.of(new Schedule.Departure(d.key(), d.value(), "a" + end + "b")));
            assertEquals("a b", Schedule.parse(described.text()).departures().get(0).description());
        }
    }

    /** Another format's header is refused as one, not read as a departure that fails to parse. */
    @Test
    void aNewerFormatIsRefusedAsOne() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> Schedule.parse("determino schedule 2\nt.0#2 -> t.1\n"));
        assertEquals("line 1: 'determino schedule 2': a format this determino doesn't read (it reads"
                + " 'determino schedule 1'); written by a newer determino?", e.getMessage());
    }

    /**
     * A description is the program's text (thread names, field names): it may hold what the line's own grammar uses,
     * and reads back as written. Agent ids are the engine's ({@code t.0}), never the program's.
     */
    @Test
    void aDescriptionMayHoldTheLinesOwnSeparators() {
        String hostile = "t.1 (a -> b = c  # d) goes before t.0 (x = y)";
        Schedule s = new Schedule(java.util.List.of(new Schedule.Departure(new Choice.Key("t.0", 2, -1), "t.1", hostile)));
        Schedule back = Schedule.parse(s.text());
        assertEquals(s, back);
        assertEquals(hostile, back.departures().get(0).description());
    }

    /** {@code # options:} is the header's line: after the departures, it is somebody's note on the schedule. */
    @Test
    void theOptionsAreTheHeaderSNotANoteAfterTheDepartures() {
        Schedule noted = Schedule.parse("determino schedule 1\nt.0#2 -> t.1    # t.1 (begin) goes before t.0 (write count)\n# options: tried with hoistedReads\n");
        assertEquals(null, noted.options(), "a note taken for what the run was recorded under");
        Schedule recorded = Schedule.parse("determino schedule 1\n# options: X86_64 2026-12-typical\nt.0#2 -> t.1\n# options: a note\n");
        assertEquals("X86_64 2026-12-typical", recorded.options());
    }

    /**
     * A held agent's stretch is a {@code hold} line, read back as written, agent ids with spaces and all; a schedule
     * written before holds were recorded has none.
     */
    @Test
    void aHoldIsALineOfItsOwn() {
        String text = "determino schedule 1\n"
                + "hold buffer of t.0 from t.0#2 to buffer of t.1#3    # the script holds T1's stores\n"
                + "hold buffer of t.1 from t.0#9\n"
                + "t.0#2 -> t.1\n";
        Schedule s = Schedule.parse(text);
        assertEquals(
                java.util.List.of(
                        new Schedule.Hold(
                                "buffer of t.0",
                                new Choice.Key("t.0", 2, -1),
                                new Choice.Key("buffer of t.1", 3, -1),
                                "the script holds T1's stores"),
                        new Schedule.Hold("buffer of t.1", new Choice.Key("t.0", 9, -1), null, null)),
                s.holds());
        assertEquals(1, s.departures().size());
        assertEquals(text, s.text());
        assertEquals(s.holds(), s.without(0, 1).holds());
        assertEquals(java.util.List.of(), Schedule.parse("determino schedule 1\nt.0#2 -> t.1\n").holds());
    }

    /** The edition's line is written {@code # edition:}; a schedule written before, with {@code # anomalies:}, still reads. */
    @Test
    void theEditionLineIsReadUnderItsOldNameToo() {
        Schedule now = Schedule.parse("determino schedule 1\n# edition: 2026-12-typical\nt.0#2 -> t.1\n");
        Schedule old = Schedule.parse("determino schedule 1\n# anomalies: 2026-12-typical\nt.0#2 -> t.1\n");
        assertEquals("2026-12-typical", now.edition());
        assertEquals("2026-12-typical", old.edition());
        assertEquals(now.text(), old.text());
        org.junit.jupiter.api.Assertions.assertTrue(old.text().contains("# edition: 2026-12-typical\n"), old.text());
    }

    /** An option is an index: a negative one is no schedule's (a hand edit), refused when read, diverged when replayed. */
    @Test
    void aNegativeOptionIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> Schedule.parse("determino schedule 1\nt#3.0 = -1\n"));
        Body choosing = ctx -> ctx.emit(ctx.choose("pick", java.util.List.of("a", "b"), 0) == 0 ? "a" : "b");
        Schedule b = Explorer.of(choosing).bound(1).reduction(Reduction.NONE).run().schedules().get("b");
        Schedule negative = new Schedule(java.util.List.of(new Schedule.Departure(b.departures().get(0).key(), -1, null)));
        assertEquals(Outcome.Kind.DIVERGED, Engine.run(choosing, new Config(Oracle.replay(negative, false))).kind());
    }

    /** A thread where the run chooses an option (a hand edit): diverged when replayed, not the program's exception. */
    @Test
    void aThreadWhereAnOptionIsChosenDiverges() {
        Body choosing = ctx -> ctx.emit(ctx.choose("pick", java.util.List.of("a", "b"), 0) == 0 ? "a" : "b");
        Schedule b = Explorer.of(choosing).bound(1).reduction(Reduction.NONE).run().schedules().get("b");
        Schedule wrong = new Schedule(java.util.List.of(new Schedule.Departure(b.departures().get(0).key(), "t.1", null)));
        Outcome o = Engine.run(choosing, new Config(Oracle.replay(wrong, false)));
        assertEquals(Outcome.Kind.DIVERGED, o.kind(), o.toString());
    }
}

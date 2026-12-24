package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Schedule;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/** A schedule as text, saved and read back; strict replay saying where it diverged; a virtual time limit. */
class SchedulesTest {
    private static final Scenario RACY = Scenario.main(examples.RacyCounter.class);

    private static Outcome lostUpdate() {
        SearchResult all = RACY.explore(2, Reduction.NEEDED_DEPARTURES, 2_000);
        Schedule lost = all.schedules().entrySet().stream().filter(e -> !e.getKey().equals("200")).findFirst().orElseThrow().getValue();
        return RACY.replay(lost);
    }

    @Test
    void aScheduleRoundTripsAsText() {
        Outcome lost = lostUpdate();
        assertNotEquals("200", lost.label());
        String text = lost.schedule().text();
        assertTrue(text.startsWith("determino schedule 1\n") && text.contains(" -> ") && text.contains("    # "), text);
        Schedule read = Schedule.parse(text);
        assertEquals(lost.schedule().departures().stream().map(d -> d.key() + " " + d.value()).toList(),
                read.departures().stream().map(d -> d.key() + " " + d.value()).toList());
        assertEquals(lost.label(), RACY.replay(read).label());
        // What people write by hand: comments, blank lines, no descriptions.
        String bare = "# a lost update\n\n" + text.lines().skip(1).map(l -> l.replaceAll("\t#.*", "")).reduce("", (a, b) -> a + b + "\n");
        assertEquals(lost.label(), RACY.replay(Schedule.parse(bare)).label());
    }

    @Test
    void strictReplaySaysWhereAndWhatItWasWhenRecorded() {
        Outcome lost = lostUpdate();
        Schedule.Departure d = lost.schedule().departures().get(0);
        // The same departure, moved to a step its agent never takes there.
        Schedule wrong = new Schedule(java.util.List.of(new Schedule.Departure(
                new nz.rd.determino.run.Choice.Key(d.key().agent(), 1_000_000, d.key().ordinal()), d.value(), d.description())));
        Outcome o = RACY.replay(wrong);
        assertEquals(Outcome.Kind.DIVERGED, o.kind(), o.toString());
        assertTrue(o.detail().contains("never reaching") || o.detail().contains("without reaching"), o.detail());
        assertTrue(o.detail().contains("when recorded: " + d.description()), o.detail());
    }

    @Test
    void aProgramThatWaitsForEverMeetsTheTimeLimit() {
        Outcome o = Scenario.of(examples.spin.Forever.class, "poll").timeLimit(Duration.ofSeconds(60)).run(Oracle.usual());
        assertEquals(Outcome.Kind.TIME_LIMIT, o.kind(), o.toString());
        assertTrue(o.virtualNanos() > 60_000_000_000L && o.virtualNanos() < 62_000_000_000L, o.virtualNanos() + " ns");
    }
}

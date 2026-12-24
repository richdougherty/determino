package nz.rd.determino;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Predicate;
import java.util.function.Supplier;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Schedule;
import nz.rd.determino.run.SearchResult;

/**
 * A test that needs one run with some outcome ("this model allows 0 0") replays a schedule recorded when a search
 * first found it: one run instead of a search. The schedules are text files under {@code src/test/resources/schedules},
 * one per key. Without one, or if it no longer gives the outcome (the program or the engine changed how the run goes),
 * the test searches as before, so it is never wrong, only slower, and says so. Run with {@code -Ddetermino.record=true}
 * to write the schedules searches find (then commit them).
 *
 * <p>Only for "some run gives it". That no run gives an outcome still takes a complete search: a schedule can't show
 * it.
 */
public final class RecordedSchedules {
    private RecordedSchedules() {}

    /** Whether searches write the schedules they find ({@code -Ddetermino.record=true}). */
    static final boolean RECORD = Boolean.getBoolean("determino.record");

    /** Where schedules are written: the module's test resources (Maven runs tests from the module's directory). */
    static final Path SOURCE = Path.of("src/test/resources/schedules");

    /** How the last {@link #gives} call was answered: "replayed", "searched", "stale, searched". For timings. */
    public static String lastHow = "";

    /**
     * Whether some run gives an outcome {@code wanted} holds for: by replaying {@code key}'s recorded schedule, which
     * must give it within {@code maxDepartures} (-1: any), else by {@code search}, whose {@link SearchResult#sought}
     * is that run.
     */
    public static boolean gives(
            String key,
            Scenario scenario,
            Predicate<Outcome> wanted,
            int maxDepartures,
            Supplier<SearchResult> search) {
        String text = recorded(key);
        boolean stale = false;
        if (text != null) {
            Schedule schedule = Schedule.parse(text);
            Outcome o = scenario.replay(schedule);
            if (o.kind() != Outcome.Kind.DIVERGED
                    && wanted.test(o)
                    && (maxDepartures < 0 || schedule.departures().size() <= maxDepartures)) {
                lastHow = "replayed";
                return true;
            }
            stale = true;
        }
        SearchResult r = search.get();
        lastHow = stale ? "stale, searched" : "searched";
        if (r.sought().isEmpty()) {
            return false;
        }
        Schedule found = r.sought().get().schedule();
        if (RECORD) {
            write(key, found.text());
        } else {
            System.err.println("RecordedSchedules: " + key + (stale ? ": the recorded schedule is stale" : ": none recorded")
                    + "; searched. Run with -Ddetermino.record=true to record it.");
        }
        return true;
    }

    /**
     * A run that gives an outcome {@code wanted} holds for: {@code key}'s recorded schedule replayed, if it still gives
     * one, else what {@code search} finds (null if nothing), whose schedule is recorded with
     * {@code -Ddetermino.record=true}. For tests that look for a known failure run by run (random seeds).
     */
    public static Outcome find(String key, Scenario scenario, Predicate<Outcome> wanted, Supplier<Outcome> search) {
        key = key.replaceAll("[^A-Za-z0-9._@=+/-]", "_");
        String text = recorded(key);
        boolean stale = false;
        if (text != null) {
            Outcome o = scenario.replay(Schedule.parse(text));
            if (o.kind() != Outcome.Kind.DIVERGED && wanted.test(o)) {
                lastHow = "replayed";
                return o;
            }
            stale = true;
        }
        Outcome found = search.get();
        lastHow = stale ? "stale, searched" : "searched";
        if (found != null) {
            if (RECORD) {
                write(key, found.schedule().text());
            } else {
                System.err.println("RecordedSchedules: " + key + (stale ? ": the recorded schedule is stale" : ": none recorded")
                        + "; searched. Run with -Ddetermino.record=true to record it.");
            }
        }
        return found;
    }

    /** The schedule recorded for {@code key}, or null. */
    static String recorded(String key) {
        try (InputStream in = RecordedSchedules.class.getResourceAsStream("/schedules/" + key + ".schedule")) {
            return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void write(String key, String text) {
        try {
            Path p = SOURCE.resolve(key + ".schedule");
            Files.createDirectories(p.getParent());
            Files.writeString(p, text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}

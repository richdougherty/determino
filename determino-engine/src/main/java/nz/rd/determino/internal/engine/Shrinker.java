package nz.rd.determino.internal.engine;

import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Schedule;
import nz.rd.determino.run.Search;

/**
 * Cuts a failing schedule down to the departures the failure needs: it drops departures, by delta debugging, while the
 * replayed run still fails. A departure is named by its agent and how many steps that agent had taken
 * ({@link Choice.Key}), not by its position in the run, so dropping one leaves the others where they were. One that
 * no longer fits the run is skipped.
 */
public final class Shrinker {
    private Shrinker() {}

    /**
     * What shrinking found.
     *
     * @param schedule the shrunk schedule: it replays, and is a local minimum, not always the global one
     * @param outcome the outcome it replays to
     * @param runs how many runs shrinking took
     */
    public record Result(Schedule schedule, Outcome outcome, int runs) {}

    /** As {@link #shrink(Body, Schedule, Predicate, UnaryOperator)}, each replay under the default config. */
    public static Result shrink(Body program, Schedule failing, Predicate<Outcome> fails) {
        return shrink(program, failing, fails, c -> c);
    }

    /**
     * Shrinks {@code failing}, replaying it each time under {@code configure} applied to a default config whose
     * oracle replays the schedule (as {@link Explorer.Setup#configure} does for a search's runs). Pass what the failing run was made under (a time limit, fairness, a hold): a schedule
     * replays only under the config it was recorded under. {@code configure} must keep the oracle it is given.
     *
     * @throws IllegalArgumentException if the schedule doesn't fail when replayed
     */
    public static Result shrink(
            Body program, Schedule failing, Predicate<Outcome> fails, UnaryOperator<Config> configure) {
        return shrink(program, failing, fails, configure, Integer.MAX_VALUE, null);
    }

    /**
     * As {@link #shrink(Body, Schedule, Predicate, UnaryOperator)}, for at most about {@code maxRuns} runs and {@code
     * maxTime} (null: no limit): the shortest schedule found by then.
     */
    public static Result shrink(
            Body program,
            Schedule failing,
            Predicate<Outcome> fails,
            UnaryOperator<Config> configure,
            int maxRuns,
            java.time.Duration maxTime) {
        long start = System.nanoTime(), limit = maxTime == null ? Long.MAX_VALUE : maxTime.toNanos();
        int runs = 1;
        Outcome best = replay(program, failing, configure);
        if (!fails(fails, best)) {
            throw new IllegalArgumentException("the schedule doesn't fail when replayed: " + best.label()
                    + " (a schedule replays only under the config it was recorded under: pass that config to shrink)");
        }
        // What the replay really departed on is the schedule from here on (skipped departures are gone already).
        for (int chunk = Math.max(1, best.schedule().departures().size() / 2); chunk >= 1; ) {
            boolean shrunk = false;
            for (int from = 0; from < best.schedule().departures().size(); from += chunk) {
                if (runs >= maxRuns || System.nanoTime() - start > limit) {
                    return new Result(best.schedule(), best, runs);
                }
                int to = Math.min(from + chunk, best.schedule().departures().size());
                Outcome o = replay(program, best.schedule().without(from, to), configure);
                runs++;
                if (fails(fails, o)
                        && o.schedule().departures().size()
                                < best.schedule().departures().size()) {
                    best = o;
                    shrunk = true;
                    break;
                }
            }
            if (!shrunk) {
                if (chunk == 1) {
                    break;
                }
                chunk /= 2;
            } else {
                chunk = Math.max(1, Math.min(chunk, best.schedule().departures().size() / 2));
            }
        }
        return new Result(best.schedule(), best, runs);
    }

    /** Whether {@code o} fails: never a run that was discarded, which is no outcome of the program's, whatever the caller's predicate says of it. */
    private static boolean fails(Predicate<Outcome> fails, Outcome o) {
        return o.kind() != Outcome.Kind.PRUNED && fails.test(o);
    }

    private static Outcome replay(Body program, Schedule schedule, UnaryOperator<Config> configure) {
        Oracle replay = Oracle.replay(schedule, true);
        Config c = configure.apply(new Config(replay));
        if (c.oracle() != replay) {
            throw new IllegalArgumentException("configure replaced the replaying oracle with " + c.oracle());
        }
        return Engine.run(program, c);
    }
}

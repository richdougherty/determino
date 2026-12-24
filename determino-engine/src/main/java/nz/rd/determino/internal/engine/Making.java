package nz.rd.determino.internal.engine;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Schedule;
import nz.rd.determino.run.Search;
import nz.rd.determino.run.SearchResult;
import nz.rd.determino.run.Spins;
import nz.rd.determino.run.Stepper;
import nz.rd.determino.run.Thrown;

/**
 * Makes the objects of {@code nz.rd.determino.run} that a user is given and never makes: their constructors aren't public,
 * so what they are made of may change in any release. {@code run.Made} is it, for this package and the layer above.
 */
public abstract class Making {
    /** Found once, and by {@link Engine} before any run: the first use could be on a thread that the run's end cuts short. */
    private static final class Holder {
        static final Making IT = find();

        private static Making find() {
            try {
                var made = Class.forName("nz.rd.determino.run.Made").getDeclaredConstructor();
                made.setAccessible(true);
                return (Making) made.newInstance();
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }
    }

    public static Making it() {
        return Holder.IT;
    }

    public abstract Outcome outcome(
            Outcome.Kind kind,
            String detail,
            List<String> output,
            Schedule schedule,
            long steps,
            long choices,
            long virtualNanos,
            long traceHash,
            Thrown thrown,
            List<Thrown> uncaught,
            String stall,
            List<String> stallRules,
            List<String> assumed,
            OptionalInt exitStatus);

    /** Without its stack, causes and suppressed exceptions, which the caller sets ({@link ThrownCopy}). */
    public abstract Thrown thrown(String className, String message, String thread);

    public abstract SearchResult result(
            Map<String, Outcome> outcomes,
            int runs,
            int pruned,
            boolean complete,
            Map<String, List<String>> races,
            Map<String, Schedule> schedules,
            int recovered,
            int recoveryRuns,
            int bound,
            Reduction reduction,
            Duration elapsed,
            String stopped,
            Spins spins,
            long spinsSkipped,
            int stepLimited,
            long mostSteps,
            long stepLimit,
            Optional<Outcome> sought);

    /** {@code setup}, as its user sees it. */
    public abstract Search search(Explorer.Setup setup);

    /**
     * Starts {@code body} under {@code config}, with a stepper in place of its oracle: at its first stop, or ended.
     *
     * @param everyStep stop before every step, not only at choices
     */
    public abstract Stepper stepper(Body body, Config config, boolean everyStep);
}

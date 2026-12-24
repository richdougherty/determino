package nz.rd.determino.run;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import nz.rd.determino.internal.engine.Body;
import nz.rd.determino.internal.engine.Config;
import nz.rd.determino.internal.engine.Explorer;
import nz.rd.determino.internal.engine.Making;

/** {@link Making}, which finds this class by its name. */
final class Made extends Making {
    @Override
    public Outcome outcome(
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
            OptionalInt exitStatus) {
        return new Outcome(
                kind,
                detail,
                output,
                schedule,
                steps,
                choices,
                virtualNanos,
                traceHash,
                thrown,
                uncaught,
                stall,
                stallRules,
                assumed,
                exitStatus);
    }

    @Override
    public Thrown thrown(String className, String message, String thread) {
        return new Thrown(className, message, thread);
    }

    @Override
    public SearchResult result(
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
            Optional<Outcome> sought) {
        return new SearchResult(
                outcomes,
                runs,
                pruned,
                complete,
                races,
                schedules,
                recovered,
                recoveryRuns,
                bound,
                reduction,
                elapsed,
                stopped,
                spins,
                spinsSkipped,
                stepLimited,
                mostSteps,
                stepLimit,
                sought);
    }

    @Override
    public Search search(Explorer.Setup setup) {
        return new Search(setup);
    }

    @Override
    public Stepper stepper(Body body, Config config, boolean everyStep) {
        return Stepper.start(body, config, everyStep);
    }
}

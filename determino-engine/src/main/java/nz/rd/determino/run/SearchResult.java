package nz.rd.determino.run;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * What a search found and how far it got. Its maps can't be changed, and are in the order the outcomes were found in.
 */
public final class SearchResult {
    private final Map<String, Outcome> outcomes;
    private final int runs;
    private final int pruned;
    private final boolean complete;
    private final Map<String, List<String>> races;
    private final Map<String, Schedule> schedules;
    private final int recovered;
    private final int recoveryRuns;
    private final int bound;
    private final Reduction reduction;
    private final Duration elapsed;
    private final String stopped;
    private final Spins spins;
    private final long spinsSkipped;
    private final int stepLimited;
    private final long mostSteps;
    private final long stepLimit;
    private final Optional<Outcome> sought;

    /** A search makes it. */
    SearchResult(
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
        outcomes = java.util.Collections.unmodifiableMap(outcomes);
        schedules = java.util.Collections.unmodifiableMap(schedules);
        races = java.util.Collections.unmodifiableMap(races);
        this.outcomes = outcomes;
        this.runs = runs;
        this.pruned = pruned;
        this.complete = complete;
        this.races = races;
        this.schedules = schedules;
        this.recovered = recovered;
        this.recoveryRuns = recoveryRuns;
        this.bound = bound;
        this.reduction = reduction;
        this.elapsed = elapsed;
        this.stopped = stopped;
        this.spins = spins;
        this.spinsSkipped = spinsSkipped;
        this.stepLimited = stepLimited;
        this.mostSteps = mostSteps;
        this.stepLimit = stepLimit;
        this.sought = sought;
    }

    /**
     * Each outcome found, by its {@link Outcome#label}: the first run that gave it, with its kind, its detail and what
     * it threw ({@link Outcome#uncaught}), which the label doesn't say.
     */
    public Map<String, Outcome> outcomes() {
        return outcomes;
    }

    /** How many runs the search made (it doesn't make those that ones it has made show would be pruned). */
    public int runs() {
        return runs;
    }

    /**
     * How many of those runs ended {@code PRUNED} ({@link Outcome.Kind#PRUNED}): abandoned by the reduction as
     * equivalent to a run it made, or not a run of the program (a load-buffering promise not kept); no outcome of the
     * program's. {@link #runs} counts them too.
     */
    public int pruned() {
        return pruned;
    }

    /** False if a limit ({@link Search#maxRuns}, {@link Search#maxTime}) stopped the search. */
    public boolean complete() {
        return complete;
    }

    /**
     * Under {@link Reduction#NEEDED_DEPARTURES}, for each outcome's schedule: what raced with each step a departure
     * made wait, in the order the races happened. It is why the departure was needed, and what a reader wants to know
     * about it ("t1 went before t0's write of v, which t1's read of v raced with").
     */
    public Map<String, List<String>> races() {
        return races;
    }

    /** By the same labels, the schedule of each of those runs ({@link Outcome#schedule}): what replays it. */
    public Map<String, Schedule> schedules() {
        return schedules;
    }

    /**
     * How many of the runs stalled ({@code STEP_LIMIT}) and were finished under an assumption: each is in {@link #outcomes} by its recovered outcome's label, which says what it assumed.
     */
    public int recovered() {
        return recovered;
    }

    /** How many runs the recoveries made, besides {@link #runs}. */
    public int recoveryRuns() {
        return recoveryRuns;
    }

    /** The most departures a run of the search may have. */
    public int bound() {
        return bound;
    }

    /** Which runs the search left out as equivalent. */
    public Reduction reduction() {
        return reduction;
    }

    /** How long the search took, by the host's clock. */
    public Duration elapsed() {
        return elapsed;
    }

    /** The limit that stopped the search ("the limit of 1000 runs"), or null if it is complete. */
    public String stopped() {
        return stopped;
    }

    /** Where it departed among a thread's repeated steps. */
    public Spins spins() {
        return spins;
    }

    /**
     * How many points of departure among repeated steps {@code spins} left out (0 under {@link Spins#EVERY}): the
     * search tried the others, so this counts runs it didn't make, not outcomes lost.
     */
    public long spinsSkipped() {
        return spinsSkipped;
    }

    /**
     * How many runs ended at the step limit ({@code STEP_LIMIT}) and were not finished by a recovery: what such a run
     * would have done past the limit, the search didn't see.
     */
    public int stepLimited() {
        return stepLimited;
    }

    /** The most steps a run of the search took that didn't end at the step limit. */
    public long mostSteps() {
        return mostSteps;
    }

    /** The steps a run of the search could take; 0 if it made no run. */
    public long stepLimit() {
        return stepLimit;
    }

    /**
     * The run {@link Search#until} stopped the search at, with its schedule ({@link Outcome#schedule}): the first, in
     * the order the search makes them, that gave what it wanted. Empty if no run did (with {@link #complete}: no run
     * within the bound gives it), or there was no {@code until}.
     */
    public Optional<Outcome> sought() {
        return sought;
    }

    /**
     * What the search covered, in a sentence: the bound, how many runs and outcomes, and, if it stopped early,
     * why and that runs it didn't make may give other outcomes.
     */
    public String summary() {
        String scope = bound == Integer.MAX_VALUE
                ? "every schedule"
                : "every schedule with at most " + bound + " departure" + (bound == 1 ? "" : "s")
                        + " from the usual order";
        String counts = runs + " run" + (runs == 1 ? "" : "s")
                + (pruned > 0 ? " (" + pruned + " pruned)" : "") + ", " + outcomes.size()
                + " outcome" + (outcomes.size() == 1 ? "" : "s");
        String assumed = recovered > 0
                ? "; " + recovered + " stalled and finished under an assumption its label states"
                : "";
        if (spinsSkipped > 0) {
            assumed += "; " + spinsSkipped + " departure" + (spinsSkipped == 1 ? "" : "s")
                    + " among a thread's repeated steps left out (" + spins + ")";
        }
        assumed += nearStepLimit();
        if (sought.isPresent()) {
            return "Found the run sought (" + sought.get().label() + ") while searching " + scope + ": " + counts
                    + " so far" + assumed + ".";
        }
        return complete
                ? "Searched " + scope + ": " + counts + assumed + "."
                : "Stopped at " + stopped + " before trying " + scope + ": " + counts + " so far" + assumed
                        + ". Runs not made may give other outcomes.";
    }

    /**
     * A warning, "; ..." to add to a sentence, if runs ended at the step limit, or one came within half of it
     * (a longer one would end there, and what it would do past it is unseen); else "".
     */
    public String nearStepLimit() {
        if (stepLimited > 0) {
            return "; " + stepLimited + " run" + (stepLimited == 1 ? "" : "s") + " ended at the step limit of "
                    + stepLimit + " steps, unfinished: a loop that never ends, or a run the limit cut short";
        }
        if (stepLimit > 0 && mostSteps >= stepLimit / 2) {
            return "; the longest run took " + mostSteps + " of the " + stepLimit
                    + " steps a run may take: a longer one would end at the limit";
        }
        return "";
    }

    /**
     * Whether every outcome found is {@link Outcome#clean()}: the run finished, and no thread died of an uncaught
     * exception. False if none was found (no run was made, or each was discarded): that shows nothing.
     */
    public boolean clean() {
        if (outcomes.isEmpty()) {
            return false;
        }
        for (Outcome o : outcomes.values()) {
            if (!o.clean()) {
                return false;
            }
        }
        return true;
    }

    /** The {@link #summary()}. */
    @Override
    public String toString() {
        return summary();
    }
}

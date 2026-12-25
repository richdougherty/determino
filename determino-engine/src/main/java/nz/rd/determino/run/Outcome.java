package nz.rd.determino.run;

import java.util.List;
import java.util.OptionalInt;

/**
 * How a run ended, what it printed, and the schedule that reproduces it.
 */
public final class Outcome {
    private final Kind kind;
    private final String detail;
    private final List<String> output;
    private final Schedule schedule;
    private final long steps;
    private final long choices;
    private final long virtualNanos;
    private final long traceHash;
    private final Thrown thrown;
    private final List<Thrown> uncaught;
    private final String stall;
    private final List<String> stallRules;
    private final List<String> assumed;
    private final OptionalInt exitStatus;

    /** A run makes it, or a copy of one: more may be known of a run in any release. */
    Outcome(
            Kind kind,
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
        exitStatus = exitStatus == null ? OptionalInt.empty() : exitStatus;
        if (exitStatus.isPresent() && kind != Kind.EXITED) {
            throw new IllegalArgumentException("an exit status for a run that ended " + kind + ", not EXITED");
        }
        uncaught = uncaught == null ? List.of() : List.copyOf(uncaught);
        stallRules = stallRules == null ? List.of() : List.copyOf(stallRules);
        assumed = assumed == null ? List.of() : List.copyOf(assumed);
        this.kind = kind;
        this.detail = detail;
        this.output = output;
        this.schedule = schedule;
        this.steps = steps;
        this.choices = choices;
        this.virtualNanos = virtualNanos;
        this.traceHash = traceHash;
        this.thrown = thrown;
        this.uncaught = uncaught;
        this.stall = stall;
        this.stallRules = stallRules;
        this.assumed = assumed;
        this.exitStatus = exitStatus;
    }

    /** How the run ended. */
    public Kind kind() {
        return kind;
    }

    /**
     * What the kind leaves out (who waits for what in a deadlock, what a replay didn't fit, what the sandbox can't
     * control); null if nothing.
     */
    public String detail() {
        return detail;
    }

    /**
     * The run's output, a line each: what the program printed to {@code System.out} and {@code System.err}. A stack trace
     * that {@code Throwable.printStackTrace()} prints isn't in it, as an outcome should not hang on one: it goes to the
     * {@code System.err} the program has set, or else to the host's.
     */
    public List<String> output() {
        return output;
    }

    /** The run's departures from the usual order: replaying it gives the same run. */
    public Schedule schedule() {
        return schedule;
    }

    /** How many steps the run took. */
    public long steps() {
        return steps;
    }

    /** How many choices the oracle made. */
    public long choices() {
        return choices;
    }

    /** How much virtual time the run took, in nanoseconds. */
    public long virtualNanos() {
        return virtualNanos;
    }

    /**
     * A hash of the run's steps in order: who took each, what it did and where in the code. Two runs of one schedule
     * that differ in it did not do the same thing, whatever they printed. Zero for an outcome made by hand.
     */
    public long traceHash() {
        return traceHash;
    }

    /** For {@code THREW}, a copy of what the thread threw, with its stack and causes; else null. */
    public Thrown thrown() {
        return thrown;
    }

    /**
     * Copies of the exceptions that killed other threads, which nothing caught, in the order they were thrown. A JVM
     * prints such an exception and goes on, and so does the run: {@link #kind} is how the run ended, whatever these
     * are. {@link #clean()} says whether the run finished with none.
     */
    public List<Thrown> uncaught() {
        return uncaught;
    }

    /**
     * For a run that ended without getting anywhere ({@code STEP_LIMIT}, {@code TIME_LIMIT}): a report of the loops
     * each thread was going round at the end, and why each was taken for work and not a spin, then every thread's state
     * and stack, in the program's terms, and how to tell determino about a loop; else null. Not part of {@link
     * #label()}: the same stall in two runs may have different stacks.
     */
    public String stall() {
        return stall;
    }

    /**
     * For a run with a {@link #stall} report: the rules ({@code pkg.Class#method[n]}) that would say the loops the
     * report names as taken for work are spins, most recently gone round first, at most three; else empty. What stall
     * recovery tries ({@code Sandbox.strictStalls} says more).
     */
    public List<String> stallRules() {
        return stallRules;
    }

    /**
     * The loop rules this run assumed and the scenario doesn't have: a run that stalled, finished again by replaying
     * its schedule with these loops taken for spins ({@code pkg.Class#method[n]}). Empty for a run with no assumption.
     * Part of the {@link #label()}, so an outcome that rests on an assumption is never taken for one that doesn't.
     */
    public List<String> assumed() {
        return assumed;
    }

    /**
     * For {@code EXITED}, the status the program gave {@code System.exit}, whole (a process's parent sees only its low
     * eight bits); else empty. Null is taken for empty.
     */
    public OptionalInt exitStatus() {
        return exitStatus;
    }

    /** How a run ended. */
    public enum Kind {
        /** Every thread of the run has ended, except daemon threads, which don't keep a run going. */
        FINISHED,
        /** The program called {@code System.exit}. */
        EXITED,
        /** Nothing can step, and some thread that isn't a daemon hasn't ended: the detail says who waits for what. */
        DEADLOCK,
        /**
         * A thread threw, ending the run ({@link #thrown}). In the sandbox that is the program's first thread: an
         * exception that kills any other thread is in {@link #uncaught}, and the run goes on.
         */
        THREW,
        /** The run took more steps than its configuration allows. */
        STEP_LIMIT,
        /** The virtual clock passed the run's time limit. */
        TIME_LIMIT,
        /** A replayed schedule no longer fits the run (the code or the settings changed): the detail says where. */
        DIVERGED,
        /**
         * The run was discarded, and is not an outcome of the program: a search abandoned it as equivalent to a run it
         * makes anyway, a read under load buffering assumed a write that never came, or the run was ended from outside
         * ({@link Stepper#abort}).
         */
        PRUNED,
        /** The program reached something the sandbox can't control: the detail says what, and how to bring it in. */
        UNSUPPORTED,
        /** A thread blocked for real, or the program's code ran on a thread the run didn't start. */
        LOST_CONTROL,
        /**
         * Two threads called into one object of a class that isn't thread-safe, at least one of them changing it, with
         * no happens-before between the calls: the detail names the object, its class, the threads and where each
         * call was made.
         */
        CONCURRENT_USE
    }

    /** Whether the run {@code FINISHED} and no thread of it died of an exception that nothing caught. */
    public boolean clean() {
        return kind == Kind.FINISHED && uncaught.isEmpty();
    }

    /**
     * A short text for the outcome, which a search groups runs by: the output's lines joined by spaces, after the kind
     * and detail unless the run {@code FINISHED}; then {@code [uncaught exception]} for each that killed a thread and
     * that the output doesn't show (the program sent {@code System.err} elsewhere, say); then, for a run that assumed
     * loops are spins, {@code [assumed spin: rules]}.
     */
    public String label() {
        String said = String.join(" ", output);
        StringBuilder unsaid = new StringBuilder();
        for (Thrown t : uncaught) {
            if (!said.contains(t.className())) {
                unsaid.append(" [uncaught ").append(t).append(']');
            }
        }
        return (kind == Kind.FINISHED ? "" : kind + (detail == null ? "" : "(" + detail + ")") + " ")
                + said
                + unsaid
                + (assumed.isEmpty() ? "" : " [assumed spin: " + String.join(", ", assumed) + "]");
    }

    /**
     * This outcome, as a run that assumed {@code rules} ({@link #assumed}): its schedule says so too, so that
     * {@code Scenario.replay} makes the same assumption.
     */
    public Outcome assuming(List<String> rules) {
        return new Outcome(
                kind,
                detail,
                output,
                schedule.assuming(rules),
                steps,
                choices,
                virtualNanos,
                traceHash,
                thrown,
                uncaught,
                stall,
                stallRules,
                rules,
                exitStatus);
    }

    private List<Object> parts() {
        return java.util.Arrays.asList(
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

    /** Whether {@code other} is an outcome that says the same in every part, its schedule and its report included. */
    @Override
    public boolean equals(Object other) {
        return other instanceof Outcome o && parts().equals(o.parts());
    }

    @Override
    public int hashCode() {
        return parts().hashCode();
    }

    /** The kind and the {@link #label()}. */
    @Override
    public String toString() {
        return kind == Kind.FINISHED ? (kind + " " + label()).trim() : label();
    }
}

package nz.rd.determino;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import nz.rd.determino.interp.Ending;
import nz.rd.determino.interp.Referee;
import nz.rd.determino.interp.sched.Order;
import nz.rd.determino.interp.sched.Recording;
import nz.rd.determino.interp.vm.Machine;

/** What a search found. An outcome that isn't here was not found; it can't happen (in this model) only if the search finished, and only as far as what it skipped (see {@link #toString}) held nothing new. */
public final class Search {
    private static final String BROKEN = "the rule is broken";

    /** The shortest run found with an outcome, how many had it, and how they ended. */
    record Found(Recording recording, int runs, Ending ending) {}

    private final Setup setup;
    private final String name;
    private final boolean canHaveAll;
    private final Code code;
    private int maxRuns;
    private Duration most;
    private final Map<String, Found> found;
    /** Of the last round, in which all the places are known where threads meet; and of all rounds. */
    private final int runs;
    private final int allRuns;
    private final int startedAgain;
    private final List<Skips> skipped;
    private final boolean finished;
    private final List<String> leftOut;
    /** What to say of the script that every run followed, or null. */
    private final String script;
    /** Another search, after this one had stopped at its bound; or null. */
    private Search then;

    Search(Setup setup, Order order, Code code, int maxRuns, Duration most, Map<String, Found> found, int runs, int allRuns, int startedAgain, boolean finished, List<Skips> skipped, List<String> leftOut, String script) {
        this.script = script;
        this.setup = setup;
        this.name = order.name();
        this.canHaveAll = order.canHaveAll();
        this.code = code;
        this.maxRuns = maxRuns;
        this.most = most;
        this.allRuns = allRuns;
        this.startedAgain = startedAgain;
        this.skipped = skipped;
        this.found = found;
        this.runs = runs;
        this.finished = finished;
        this.leftOut = leftOut;
    }

    /**
     * This one had only a part of these bounds; {@code then}, if there is one, had the rest and went on in its own way. What that one found counts, but
     * not that a run of it was cut.
     */
    Search partOf(int maxRuns, Duration most, Search then) {
        this.maxRuns = maxRuns;
        this.most = most;
        this.then = then;
        if (then != null) {
            then.found.values().removeIf(f -> f.ending == Ending.CUT || f.ending == Ending.SPINS);
        }
        return this;
    }

    boolean triedAll() {
        return finished;
    }

    public Set<String> outcomes() {
        Set<String> all = new TreeSet<>(found.keySet());
        if (then != null) {
            all.addAll(then.found.keySet());
        }
        return all;
    }

    private Found found(String outcome) {
        Found f = found.get(outcome);
        return f != null || then == null ? f : then.found.get(outcome);
    }

    /** Those of runs that ended this way. */
    public Set<String> outcomes(Ending ending) {
        Set<String> all = outcomes();
        all.removeIf(o -> !found(o).ending.is(ending));
        return all;
    }

    /** All the runs that were made, also those before it started over. */
    public int runs() {
        return allRuns + (then == null ? 0 : then.allRuns);
    }

    /** Whether the search has nothing left that it would try, and every run came to its end. It may have {@link #skipped} runs that it took for others over again. */
    public boolean finished() {
        return finished && outcomes(Ending.CUT).isEmpty();
    }

    /** The ways of leaving runs out that were on. Empty: every order there is was tried, if it {@link #finished}. */
    public List<Skips> skipped() {
        return skipped;
    }

    /** What may happen to a program in earnest and was not let happen here: "everything" is without it. */
    public List<String> leftOut() {
        return leftOut;
    }

    /** The shortest run found with this outcome. */
    public Run run(String outcome) {
        Found f = found(outcome);
        if (f == null) {
            throw new AssertionError("not found: " + outcome + "\n" + this);
        }
        List<Put> puts = setup.changes();
        return new Run(setup, code, new Referee.Made(setup.referee(code).watched(code.entry(), f.recording, Put.before(puts, null)), f.recording), puts);
    }

    /** Every outcome found is as {@code rule} says. Fails too if the search stopped at its bound: see {@link #assertAlwaysWithinBound}. */
    public void assertAlways(Predicate<String> rule) {
        assertAlwaysWithinBound(rule);
        assertTriedEverything();
    }

    /** A bound so low that no run says anything of the program must not pass for "it held". */
    private void assertTriedSomething() {
        if (outcomes().isEmpty()) {
            throw new AssertionError("no run was finished within the bound: " + this);
        }
    }

    private void assertTriedEverything() {
        if (!finished()) {
            Set<String> cut = outcomes(Ending.CUT);
            throw new AssertionError("held in every run that was tried" + (finished ? "" : ", but the search " + stopped() + (canHaveAll ? ": raise the bound, or ask only for what is within it" : ": this one never tries everything, so ask only for what is within the bound"))
                    + (cut.isEmpty() ? "" : "; and some runs were cut, perhaps since they go round for ever:\n" + this + "\n\n" + run(cut.iterator().next()).report(null)));
        }
    }

    /** As {@link #assertAlways}, content with the runs that were tried. */
    public void assertAlwaysWithinBound(Predicate<String> rule) {
        assertTriedSomething();
        for (String o : outcomes()) {
            if (found(o).ending != Ending.CUT && !rule.test(o)) {
                throw new AssertionError("an outcome breaks the rule: " + o + "\n" + this + "\n\n" + run(o).report(r -> rule.test(r.outcome())));
            }
        }
    }

    /** No run found ended this way: {@code assertNever(Ending.STUCK)}. Fails too if the search stopped at its bound. */
    public void assertNever(Ending ending) {
        assertNeverWithinBound(ending);
        assertTriedEverything();
    }

    /** As {@link #assertNever}, content with the runs that were tried. */
    public void assertNeverWithinBound(Ending ending) {
        assertTriedSomething();
        for (String o : outcomes(ending)) {
            throw new AssertionError("a run ends " + ending + ": " + o + "\n" + this + "\n\n" + run(o).report(r -> !r.ending().is(ending)));
        }
    }

    public void assertSometimes(String outcome) {
        if (found(outcome) == null) {
            throw new AssertionError("not found: " + outcome + "\n" + this);
        }
    }

    /**
     * Searches once more, and asks {@code rule} between every two steps of every run. Steps are those that threads could
     * disagree about: what a thread does to a field that no other touches at the same time is seen with its next step.
     */
    public void everywhere(Predicate<World> rule) {
        Search s = setup.search(code, maxRuns, most, () -> (vm, could) -> {
            if (!rule.test(new World(vm))) {
                throw new Machine.Ended(BROKEN);
            }
        });
        Found broken = s.found(BROKEN);
        if (broken != null && broken.ending == Ending.LEFT) {
            int step = broken.recording.steps();
            Run run = new Run(setup, code, setup.referee(code).fork(code.entry(), broken.recording, step, 0));
            throw new AssertionError(BROKEN + " before step " + step + " of this run\n\n" + run.report(null));
        }
        s.assertTriedEverything();
    }

    private String stopped() {
        return "(" + name + ") stopped at its bound, after " + runs() + " runs" + (then == null ? "" : ", " + then.allRuns + " of them in random orders") + (runs() < maxRuns ? " and " + most : "");
    }

    /** The outcomes, one a line, with how many runs had it and how long the shortest was; then how far the search went. */
    @Override
    public String toString() {
        StringBuilder b = new StringBuilder();
        found.forEach((o, f) -> b.append("%8d %s, shortest %3d steps   %s\n".formatted(f.runs, f.runs == 1 ? "run " : "runs", f.recording.steps(), o)));
        if (then != null) {
            then.found.forEach((o, f) -> b.append(found.containsKey(o) ? "" : "%8d %s, shortest %3d steps   %s   (random orders)\n".formatted(f.runs, f.runs == 1 ? "run " : "runs", f.recording.steps(), o)));
        }
        String left = script == null ? "" : " that was left open";
        b.append(!finished ? "The search " + stopped() : (!finished() ? "Some runs were cut, and what they would have come to was not tried. All else was" : "Every order was tried" + left + (skipped.isEmpty() ? "" : " but for those skipped")) + (then == null ? ", in " + runs + " runs" : ""));
        int givenUp = runs - found.values().stream().mapToInt(Found::runs).sum();
        b.append(givenUp == 0 ? "" : ", " + givenUp + " of " + (finished ? "them" : "the last " + runs + (then == null ? "" : " depth first")) + " given up on the way: they came to where another run had been, or are none that a processor makes" + (script == null ? "" : ", or could not follow the script"));
        b.append(startedAgain == 0 ? "" : ". Before that, " + (allRuns - runs) + " more in " + startedAgain + (startedAgain == 1 ? " round" : " rounds") + " that each ended at a new place where threads meet");
        b.append(script == null ? "" : ".\n" + script);
        List<Skips> same = new ArrayList<>(skipped);
        boolean early = same.remove(Skips.WHO_INITIALIZES_THE_JDK);
        b.append(same.isEmpty() ? "" : ".\nSkipped, as nothing new: " + same.stream().map(Skips::toString).collect(java.util.stream.Collectors.joining(", ")));
        b.append(early ? ".\nSkipped, though it can happen: " + Skips.WHO_INITIALIZES_THE_JDK : "");
        return b.append(leftOut.isEmpty() ? "" : ".\nCan happen in earnest, and was not let happen here:\n  " + String.join("\n  ", leftOut)).toString();
    }
}

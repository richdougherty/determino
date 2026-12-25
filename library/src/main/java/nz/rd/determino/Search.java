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

    /** The shortest run found with an outcome, how many had it, how they ended, and which run of the search was the first. */
    record Found(Recording recording, int runs, Ending ending, int firstIn) {}

    private final Setup setup;
    private final String name;
    private final boolean canHaveAll;
    private final Code code;
    private final int maxRuns;
    private final Duration most;
    private final Map<String, Found> found;
    /** Of the last round, in which all the places are known where threads meet; and of all rounds. */
    private final int runs;
    private final int allRuns;
    private final int otherRuns;
    private final int otherRunsCut;
    private final int startedAgain;
    private final List<Skips> skipped;
    private final boolean finished;
    private final List<String> leftOut;
    private final Set<String> unordered;
    /** What to say of the script that every run followed, or null. */
    private final String script;

    Search(Setup setup, Order order, Code code, int maxRuns, Duration most, Map<String, Found> found, int runs, int allRuns, int otherRuns, int otherRunsCut, int startedAgain, boolean finished, List<Skips> skipped, List<String> leftOut, Set<String> unordered, String script) {
        this.script = script;
        this.setup = setup;
        this.name = order.name();
        this.canHaveAll = order.canHaveAll();
        this.code = code;
        this.maxRuns = maxRuns;
        this.most = most;
        this.allRuns = allRuns;
        this.otherRuns = canHaveAll ? otherRuns : 0; // of a search that has only such there is nothing to tell apart
        this.otherRunsCut = canHaveAll ? otherRunsCut : 0; // else they are an outcome
        this.startedAgain = startedAgain;
        this.skipped = skipped;
        this.found = found;
        this.runs = runs;
        this.finished = finished;
        this.leftOut = leftOut;
        this.unordered = unordered;
    }

    public Set<String> outcomes() {
        return new TreeSet<>(found.keySet());
    }

    /** Those of runs that ended this way. */
    public Set<String> outcomes(Ending ending) {
        Set<String> all = outcomes();
        all.removeIf(o -> !found.get(o).ending.is(ending));
        return all;
    }

    /** All the runs that were made, also those before it started over. */
    public int runs() {
        return allRuns;
    }

    /** In which run of the search this outcome was first met, counted from 1. */
    public int firstIn(String outcome) {
        if (!found.containsKey(outcome)) {
            throw new AssertionError("not found: " + outcome + "\n" + this);
        }
        return found.get(outcome).firstIn;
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

    /**
     * The program's fields that its threads were seen to share with neither {@code volatile} nor a lock between them, nor a start or join.
     * Where threads take turns ({@code Platform.sequential()}) they look as if they were volatile; on a real processor they needn't.
     */
    public Set<String> unordered() {
        return unordered;
    }

    /** The shortest run found with this outcome. */
    public Run run(String outcome) {
        Found f = found.get(outcome);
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
        assertOrdered();
    }

    /** A bound so low that no run says anything of the program must not pass for "it held". */
    private void assertTriedSomething() {
        if (outcomes().isEmpty()) {
            throw new AssertionError("no run was finished within the bound: " + this);
        }
    }

    /** A run that had to be stopped has no outcome to ask about: it may never end, and that is no way for a rule to hold. */
    private void assertNoneCut() {
        for (String o : outcomes(Ending.CUT)) {
            throw new AssertionError("a run did not end, and was stopped (" + o + "). Perhaps it never ends, as where a thread waits in a loop for what doesn't come, or for a field that is neither volatile nor locked"
                    + "\n\n" + run(o).report(null) + "\n\nWhat the search found:\n" + this);
        }
    }

    private void assertTriedEverything() {
        assertNoneCut();
        if (!finished) {
            throw new AssertionError("held in every run that was tried, but the search " + stopped()
                    + (canHaveAll ? ": raise the bound, or ask only for what is within it" + otherWay() : ": this one never tries everything, so ask only for what is within the bound"));
        }
    }

    /** Neither way of skipping is always the shorter: a lock's queue comes to its end by orders, a callback by states. */
    private String otherWay() {
        return !canHaveAll || !skipped.contains(Skips.STATES_SEEN) ? "" : ". Another way of skipping may come to the end: Determino.on(...).without(Skips.STATES_SEEN)";
    }

    /** "Always" is more than was tried where the program leaves it to the processor what a thread sees. */
    private void assertOrdered() {
        if (!unordered.isEmpty()) {
            throw new AssertionError("held in every order that was tried, but only with threads that take turns. " + moreOnAProcessor()
                    + " Or use the assertion that ends in WithinBound, if taking turns is enough for you.\n\nWhat the search found:\n" + this);
        }
    }

    private String moreOnAProcessor() {
        return "Threads share " + String.join(", ", unordered) + " with neither volatile nor a lock between them, so a real JVM may show more than was tried here:"
                + " a write that is seen late, or never, or before an earlier one. Make it volatile, or lock it; or search as well on Platform.hotspot(Platform.Arch.AARCH64, Platform.Tier.C2).";
    }

    /** As {@link #assertAlways}, content with the runs that were tried. A run that had to be stopped fails it, whatever the rule. */
    public void assertAlwaysWithinBound(Predicate<String> rule) {
        assertTriedSomething();
        for (String o : outcomes()) {
            if (found.get(o).ending != Ending.CUT && !rule.test(o)) {
                throw new AssertionError("an outcome breaks the rule: " + o + "\n\n" + run(o).report(r -> rule.test(r.outcome())) + "\n\nWhat the search found:\n" + this);
            }
        }
        assertNoneCut();
    }

    /** No run found ended this way: {@code assertNever(Ending.STUCK)}. Fails too if the search stopped at its bound. */
    public void assertNever(Ending ending) {
        assertNeverWithinBound(ending);
        assertTriedEverything();
        assertOrdered();
    }

    /** As {@link #assertNever}, content with the runs that were tried. A run that had to be stopped fails it too. */
    public void assertNeverWithinBound(Ending ending) {
        assertTriedSomething();
        for (String o : outcomes(ending)) {
            throw new AssertionError("a run ends " + ending + ": " + o + "\n\n" + run(o).report(r -> !r.ending().is(ending)) + "\n\nWhat the search found:\n" + this);
        }
        assertNoneCut();
    }

    public void assertSometimes(String outcome) {
        if (!found.containsKey(outcome)) {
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
        Found broken = s.found.get(BROKEN);
        if (broken != null && broken.ending == Ending.LEFT) {
            int step = broken.recording.steps();
            Run run = new Run(setup, code, setup.referee(code).fork(code.entry(), broken.recording, step, 0));
            throw new AssertionError(BROKEN + " before step " + step + " of this run\n\n" + run.report(null));
        }
        s.assertTriedEverything();
    }

    private String random() {
        return otherRuns == 0 ? "" : ", " + otherRuns + " of them in random orders";
    }

    private String stopped() {
        return "(" + name + ") stopped at its bound, after " + runs() + " runs" + random() + (runs() < maxRuns ? " and " + most : "");
    }

    /** The outcomes, one a line, with how many runs had it and how long the shortest was; then how far the search went. */
    @Override
    public String toString() {
        StringBuilder b = new StringBuilder();
        found.forEach((o, f) -> b.append("%8d %s, shortest %3d steps   %s\n".formatted(f.runs, f.runs == 1 ? "run " : "runs", f.recording.steps(), o)));
        String left = script == null ? "" : " that was left open";
        b.append(!finished ? "The search " + stopped() : (!finished() ? "Some runs were cut, and what they would have come to was not tried. All else was" : "Every order was tried" + left + (skipped.isEmpty() ? "" : " but for those skipped")) + ", in " + allRuns + " runs" + random());
        int givenUp = runs - found.values().stream().mapToInt(Found::runs).sum();
        b.append(startedAgain == 0 ? "" : ". It began again " + (startedAgain == 1 ? "once" : (startedAgain == 2 ? "twice" : startedAgain + " times")) + ", each time at a new place where threads meet; the last time it made " + runs + " runs");
        b.append(givenUp <= 0 ? "" : ". " + givenUp + " of " + (startedAgain == 0 ? "them" : "those") + " given up on the way: they came to where another run had been" + (setup.turns() ? "" : ", or the processor would have begun them again") + (script == null ? "" : ", or could not follow the script"));
        b.append(otherWay());
        b.append(otherRunsCut == 0 ? "" : ". " + otherRunsCut + " in random orders went on for so many steps that they were stopped, and count for nothing: perhaps threads go round");
        b.append(script == null ? "" : ".\n" + script);
        b.append(unordered.isEmpty() ? "" : ".\n" + moreOnAProcessor().replaceFirst("\\.$", ""));
        List<Skips> same = new ArrayList<>(skipped);
        boolean early = same.remove(Skips.WHO_INITIALIZES_THE_JDK);
        b.append(same.isEmpty() ? "" : ".\nSkipped, as nothing new: " + same.stream().map(Skips::toString).collect(java.util.stream.Collectors.joining(", ")));
        b.append(early ? ".\nNot always so in earnest: " + Skips.WHO_INITIALIZES_THE_JDK : "");
        return b.append(leftOut.isEmpty() ? "" : ".\nCan happen in earnest, and was not let happen here:\n  " + String.join("\n  ", leftOut)).toString();
    }
}

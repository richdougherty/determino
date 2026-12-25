package nz.rd.determino.internal.engine;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Set;
import java.util.HashSet;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import nz.rd.determino.internal.engine.EngineStats;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Progress;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Schedule;
import nz.rd.determino.run.Search;
import nz.rd.determino.run.SearchResult;
import nz.rd.determino.run.Spins;

/**
 * A bounded search: every run within {@code bound} departures from the usual order, each run made from scratch.
 *
 * <p>Two steps <em>conflict</em> ({@link Op#conflicts}) if one changes what the other reads or changes. The order of
 * two steps that don't conflict can't change how the run ends, so of the runs that differ only in such orders, one
 * is enough. Two reductions use this to skip runs:
 *
 * <ul>
 *   <li>{@link Reduction#NEEDED_DEPARTURES} loses no outcome within the bound (among a thread's repeated steps, as
 *       {@link Spins} allows). A departure passes over the agent that would usually step, and that agent's step
 *       waits. If nothing that happens while it waits conflicts with that step, and no thread is blocked waiting
 *       for what that step would change, the departure wasn't needed: letting the step go first and departing after
 *       it gives a run with the same conflicting steps in the same order, with no more departures. So the search
 *       abandons such a run at the moment the passed-over agent steps. The runs left are those whose every
 *       departure comes before a step that something raced with. This relies on the usual order depending only on
 *       which thread is running ({@link Config#oldestFirst}); with the order of most recent use it loses outcomes.
 *   <li>{@link Reduction#SLEEP_SETS} (Godefroid) loses no outcome only without a bound. Once the search has tried an
 *       agent's step from some point, that agent is <em>asleep</em> in the later branches from that point, until a
 *       step that conflicts with its own is taken; a run that could go on only with a sleeping agent is abandoned.
 *       Of the equivalent runs it keeps the first in the usual order, which is not always the one with the fewest
 *       departures, so under a bound it loses outcomes.
 * </ul>
 */
public final class Explorer {
    /** What a search does about the runs that ones it has made show would be pruned ({@link Siblings}). */
    enum Foresight {
        /** Leaves them out. */
        ON,
        /** Makes and counts them, as any other. */
        OFF,
        /** Makes them, fails if one isn't pruned, and doesn't count them: the result is as {@link #ON}'s. */
        CHECKED;

        static Foresight usual() {
            return valueOf(nz.rd.determino.internal.engine.SystemProperties.choice(
                            nz.rd.determino.internal.engine.SystemProperties.INTERNAL_SEARCH_FORESIGHT,
                            "on",
                            "on",
                            "off",
                            "checked")
                    .toUpperCase(java.util.Locale.ROOT));
        }
    }

    /**
     * What a recovery made of a run that stalled: {@code outcome} the run finished under some assumption
     * ({@link Outcome#assumed}), or null if it couldn't be; {@code runs} how many runs it took.
     */
    public record Recovered(Outcome outcome, int runs) {}

    /** What {@link Setup#check} hands each run to. */
    @FunctionalInterface
    public interface Check {
        /**
         * The outcome to count for a run that gave {@code made}: {@code made}, or another. {@code again} makes the same
         * run again (same choices, same configuration) on the body given, and returns its outcome.
         */
        Outcome check(Outcome made, Function<Body, Outcome> again);
    }

    private final Body program;
    private final int bound;
    private final Reduction reduction;
    private final int maxRuns;
    private boolean oldestFirst = true;
    private Foresight foresight = Foresight.ON;
    /** {@link Setup#finishes}. */
    private boolean finishes;
    /** What a run's configuration adds to the search's own (a time limit, time that passes only when idle). */
    private UnaryOperator<Config> configure = c -> c;

    private final Map<String, Outcome> outcomes = new LinkedHashMap<>();
    private final Map<String, Schedule> schedules = new LinkedHashMap<>();
    private final Map<String, List<String>> races = new HashMap<>();
    private int runs;
    private Spins spins = Spins.EVERY;
    private long spinsSkipped;
    private int pruned;
    /** Runs that ended STEP_LIMIT, unrecovered; the most steps of a run that didn't; the limit ({@link SearchResult}). */
    private int stepLimited;
    private long mostSteps, stepLimit;
    /** Set when a run the search wanted was not made: the limit that stopped it. */
    private String stopped;

    private final long started = System.nanoTime();
    private long deadline = Long.MAX_VALUE;
    private Duration maxTime;
    private Consumer<Progress> progress;
    private long progressNanos, nextProgress;
    /** What to make of a run that stalls; null for nothing. */
    private Function<Outcome, Recovered> recovery;
    /** What checks each run's outcome; null for nothing. */
    private Check check;
    /** What the search stops at ({@link Search#until}); null for nothing. */
    private Predicate<Outcome> until;
    /** The first run {@link #until} held for. */
    private Outcome match;

    private int recovered, recoveryRuns;

    private Explorer(Body program, int bound, Reduction reduction, int maxRuns) {
        this.program = program;
        this.bound = bound;
        this.reduction = reduction;
        this.maxRuns = maxRuns;
    }

    /** A search of {@code program}, to configure and {@link Setup#run}. */
    public static Setup of(Body program) {
        return new Setup(program);
    }

    /**
     * A search being set up. By default: no bound, {@link Reduction#NEEDED_DEPARTURES} with a bound and
     * {@link Reduction#SLEEP_SETS} without one, no limit on runs or time, and nothing reported while it runs.
     */
    public static final class Setup {
        private final Body program;
        private int bound = Integer.MAX_VALUE;
        private Reduction reduction;
        private Spins spins = defaultSpins();
        private int maxRuns = Integer.MAX_VALUE;
        private Duration maxTime;
        private boolean oldestFirst = true;
        private boolean unchecked;
        private Foresight foresight = Foresight.usual();
        private boolean finishes = foresight == Foresight.CHECKED;
        private UnaryOperator<Config> configure = c -> c;
        private Function<Outcome, Recovered> recovery;
        private Check check;
        private Predicate<Outcome> until;
        private Consumer<Progress> progress;
        private Duration progressEvery = Duration.ofSeconds(2);
        private int threads = (int) nz.rd.determino.internal.engine.SystemProperties.number(
                nz.rd.determino.internal.engine.SystemProperties.INTERNAL_SEARCH_THREADS, 1);

        private Setup(Body program) {
            this.program = program;
        }

        /** The most departures from the usual order a run may have. */
        public Setup bound(int bound) {
            if (bound < 0) {
                // Taken as given, a negative bound would prune the usual run itself ("at most -1 departures") and find nothing.
                throw new IllegalArgumentException("bound " + bound + ": a bound can't be negative");
            }
            this.bound = bound;
            return this;
        }

        /** Which runs to leave out as equivalent to one the search makes. */
        public Setup reduction(Reduction reduction) {
            this.reduction = java.util.Objects.requireNonNull(reduction, "reduction");
            return this;
        }

        /** {@link Spins#FIBONACCI}, unless {@code -Ddetermino.internal.searchSpins} names another (for a suite). */
        private static Spins defaultSpins() {
            String named = nz.rd.determino.internal.engine.SystemProperties.text(
                    nz.rd.determino.internal.engine.SystemProperties.INTERNAL_SEARCH_SPINS);
            return named == null ? Spins.FIBONACCI : Spins.valueOf(named);
        }

        /**
         * Where to depart among a thread's repeated steps ({@link Spins}): by default {@link Spins#FIBONACCI}; set
         * {@link Spins#EVERY} where an outcome may depend on exactly how many times a loop went round.
         */
        public Setup spins(Spins spins) {
            this.spins = java.util.Objects.requireNonNull(spins);
            return this;
        }

        /** Stops the search after this many runs; it is then not {@link SearchResult#complete}. */
        public Setup maxRuns(int maxRuns) {
            if (maxRuns < 0) {
                // Taken as given, a negative limit would stop a search at once ("the limit of -5 runs").
                throw new IllegalArgumentException("maxRuns " + maxRuns + ": a limit on runs can't be negative");
            }
            this.maxRuns = maxRuns;
            return this;
        }

        /** Stops the search once it has taken this long by the host's clock; it is then not {@link SearchResult#complete}. */
        public Setup maxTime(Duration maxTime) {
            this.maxTime = maxTime;
            return this;
        }

        /**
         * Passes each run's configuration through {@code configure} (a time limit, time that passes only when idle),
         * after what it already goes through: a scenario's search starts with the scenario's own settings.
         * The search's own oracle, listener and fairness stay. With {@link #threads} above one it is called on the
         * worker threads, for several runs at once.
         */
        public Setup configure(UnaryOperator<Config> configure) {
            UnaryOperator<Config> before = this.configure;
            this.configure = c -> configure.apply(before.apply(c));
            return this;
        }

        /**
         * Hands each run that stalls at the step limit to {@code recovery}. If it finishes the run under an assumption,
         * the search records that outcome (whose label says what it assumed) in the stalled run's place, and goes on
         * from the stalled run as it would have. Each recovered outcome is one run the program can make under its
         * assumption, not a search of them. With {@link #threads} above one it is called on the worker threads, for
         * several runs at once, and also for runs past a {@link #maxRuns} limit that the result then leaves out.
         */
        public Setup recovery(Function<Outcome, Recovered> recovery) {
            this.recovery = recovery;
            return this;
        }

        /**
         * Hands each run that isn't abandoned to {@code check}, before any recovery: the outcome it returns is the
         * run's. With {@link #threads} above one it is called on the worker threads, for several runs at once.
         */
        public Setup check(Check check) {
            this.check = check;
            return this;
        }

        /** {@link Search#until}: the outcome as counted, after {@link #check} and any {@link #recovery}. */
        public Setup until(Predicate<Outcome> wanted) {
            this.until = wanted;
            return this;
        }

        /**
         * Calls {@code progress} every two seconds while the search runs, on the thread that called {@link #run} (one
         * call at a time, whatever {@link #threads} is).
         */
        public Setup onProgress(Consumer<Progress> progress) {
            this.progress = progress;
            return this;
        }

        /** As {@link #onProgress(Consumer)}, at an interval of the caller's. */
        public Setup onProgress(Duration every, Consumer<Progress> progress) {
            this.progressEvery = every;
            this.progress = progress;
            return this;
        }

        /** The usual order chosen: false for the order of most recent use, to measure what it loses. */
        Setup oldestFirst(boolean oldestFirst) {
            this.oldestFirst = oldestFirst;
            return this;
        }

        /**
         * Makes runs on {@code n} worker threads at once; 1, the default (or {@code -Ddetermino.internal.searchThreads}), makes them one at a time on the calling
         * thread; 0 or less, as many as {@link Runtime#availableProcessors()}. Runs are independent (each is made from
         * scratch), and the result is merged in the order the depth-first search makes them, whatever order they end
         * in: a search that completes gives the result it gives on one thread (the same outcomes in the same order,
         * each with the same schedule, outcome and races, and the same counts), and so does one stopped by
         * {@link #maxRuns}, which counts the same first runs in depth-first order; a few runs past the limit may be made
         * and left out. A search stopped by {@link #maxTime} reports every run finished by then, including those
         * still being made when time ran out and any finished ahead of the depth-first order, so its runs are not
         * always the first ones in that order; an interrupt of the calling thread stops it the same way. What the
         * program shares between runs ({@link Body} state outside a run, a {@link #configure} or {@link #recovery}
         * function, a recording) has to be safe to use from several threads.
         */
        public Setup threads(int n) {
            this.threads = n;
            return this;
        }

        /** What to do about runs that others show would be pruned: for tests. */
        Setup foresight(Foresight foresight) {
            this.foresight = foresight;
            return this;
        }

        /**
         * Whether to check every pruned run, whatever showed that it was needless: it is finished, in the usual order, and a
         * complete search fails if none of the runs it counted ended as that one did. The result is as without. On if the
         * system property has the foresight checked.
         */
        Setup finishes(boolean finishes) {
            this.finishes = finishes;
            return this;
        }

        /** Allows sleep sets under a bound, to measure what they lose. */
        Setup unchecked() {
            this.unchecked = true;
            return this;
        }

        /** Longer than any search: past it, a limit's nanoseconds added to the clock's could overflow. */
        private static final Duration FOREVER = Duration.ofDays(36_500);

        /** This search as its user sees it, to set up further and run. */
        public Search search() {
            return Making.it().search(this);
        }

        /** Makes the runs. */
        public SearchResult run() {
            Reduction r = reduction != null
                    ? reduction
                    : bound < Integer.MAX_VALUE ? Reduction.NEEDED_DEPARTURES : Reduction.SLEEP_SETS;
            if (r == Reduction.SLEEP_SETS && bound < Integer.MAX_VALUE && !unchecked) {
                throw new IllegalArgumentException(
                        "sleep sets lose outcomes under a bound: use NEEDED_DEPARTURES, or no bound");
            }
            int threads = this.threads > 0 ? this.threads : Runtime.getRuntime().availableProcessors();
            Explorer e = new Explorer(program, bound, r, maxRuns);
            e.spins = spins;
            e.oldestFirst = oldestFirst;
            e.foresight = foresight;
            e.finishes = finishes;
            e.configure = configure;
            e.recovery = recovery;
            e.check = check;
            e.until = until;
            e.progress = progress;
            e.progressNanos = progressEvery.toNanos();
            e.deadline = maxTime == null || maxTime.compareTo(FOREVER) > 0 ? Long.MAX_VALUE : e.started + maxTime.toNanos();
            e.maxTime = maxTime;
            e.nextProgress = e.started + e.progressNanos;
            if (threads == 1) {
                e.explore(Child.FIRST);
            } else {
                new ParallelSearch(e, threads).run();
            }
            e.checkNeedless();
            if (Log.on()) {
                Log.say("search ends: " + e.runs + " runs, " + e.outcomes.size() + " outcomes");
            }
            return Making.it().result(
                    e.outcomes,
                    e.runs,
                    e.pruned,
                    e.stopped == null,
                    e.races,
                    e.schedules,
                    e.recovered,
                    e.recoveryRuns,
                    bound,
                    r,
                    Duration.ofNanos(System.nanoTime() - e.started),
                    e.stopped,
                    spins,
                    e.spinsSkipped,
                    e.stepLimited,
                    e.mostSteps,
                    e.stepLimit,
                    Optional.ofNullable(e.match));
        }
    }

    /**
     * A run the search will make: {@code base}'s first {@code cut} choices, then {@code alt} (none for the first run),
     * then the usual order, with {@code sleep} asleep after the prefix and {@code departures} made in it. The prefix is
     * kept as a cut of the run it departs from, so a run's many alternatives share one list. {@code leaf} is its place
     * among its siblings, if they may show that it would be pruned ({@link Siblings}); else null. {@code atOnce} if it
     * would be pruned as it takes {@code alt}: a step passed over earlier in the prefix, that nothing has raced with.
     * {@code passed} is what each step did that the prefix's departures pass over ({@link Recorded#passed}). {@code did} is
     * for the run to say what {@code alt}'s step did, for its later siblings, in which {@code alt} is asleep; null if none is
     * to know. So a run that has such a sibling before it is made after it. {@code way} is the step the prefix ends with or
     * in, if what it does another way is to be asked; else null. {@code skipped} if the search leaves the run out, and it is
     * here only to be checked ({@link Setup#finishes}).
     */
    record Child(
            List<Object> base,
            int cut,
            Object alt,
            Map<String, Recorded.Did> sleep,
            int departures,
            Siblings.Leaf leaf,
            boolean atOnce,
            List<Op> passed,
            Recorded.Did did,
            Recorded.Way way,
            boolean skipped) {
        static final Child FIRST = new Child(List.of(), 0, null, Map.of(), 0, null, false, List.of(), null, null, false);

        /** Whether this run would be pruned, as far as {@code among}, those of its siblings made so far, shows. */
        boolean foretold(Siblings among) {
            return skipped || atOnce || (leaf != null && among.foretell(leaf));
        }

        /** As {@link #foretold(Siblings)}, by the siblings the search has counted. */
        boolean foretold() {
            return foretold(leaf == null ? null : leaf.among());
        }

        List<Object> prefix() {
            List<Object> p = new ArrayList<>(cut + 1);
            p.addAll(base.subList(0, cut));
            if (alt != null) {
                p.add(alt);
            }
            return p;
        }
    }

    /**
     * What one run gave, before it is counted: its outcome as shown ({@code shown}, after any recovery; null if it was
     * pruned), what raced in it, whether a recovery finished it and how many runs that took, and the
     * runs it exposes, in the order the search makes them; how many steps the run took (before any recovery) and could;
     * and what it shows its later siblings, if it is a leaf (or null). {@code needless} is how a pruned run ended that was
     * finished all the same; else null.
     */
    record Made(
            Outcome shown,
            Supplier<List<String>> raced,
            boolean recovered,
            int recoveryRuns,
            List<Child> children,
            long spinsSkipped,
            long steps,
            long stepLimit,
            Siblings.Shown did,
            Outcome needless) {
        private Made racing(Supplier<List<String>> raced) {
            return new Made(shown, raced, recovered, recoveryRuns, children, spinsSkipped, steps, stepLimit, did, needless);
        }
    }

    /** The labels of {@link #outcomes}, for {@link #toWait}, which other threads call. */
    private final Set<String> counted = ConcurrentHashMap.newKeySet();

    /**
     * {@code m}, made ahead of its turn to be counted, without the run: a slow run may have thousands wait for it, each of
     * which would keep what its run looked at. What raced in it is wanted only if its outcome is a new one.
     */
    Made toWait(Made m) {
        if (m.shown() == null || counted.contains(m.shown().label())) {
            return m.racing(List::of);
        }
        List<String> raced = m.raced().get();
        return m.racing(() -> raced);
    }

    /** Whether a run that is left out is made all the same, for {@link #checkForetold} and {@link #checkNeedless} to look at. */
    boolean checksForesight() {
        return foresight == Foresight.CHECKED || finishes;
    }

    /** How the runs ended that were pruned and finished all the same, each label with the first of them. */
    private final Map<String, List<Object>> needless = new LinkedHashMap<>();

    /** Notes how the run {@code at} ended, if it was pruned and finished all the same, for {@link #checkNeedless}. */
    void note(Child at, Made m) {
        Outcome end = m.needless() != null ? m.needless() : at.skipped() ? m.shown() : null;
        if (end != null && end.kind() != Outcome.Kind.STEP_LIMIT) {
            needless.computeIfAbsent(ending(end), label -> at.prefix());
        }
    }

    /**
     * How a run ended, for {@link #checkNeedless}: its label. Two uses that race end a run, and are no steps, so a run that
     * would have met another race first may be pruned: a search that reports one race may leave out others, and all
     * reports count as one ending. What a search must not do is report none, or lose an ending of another kind.
     */
    static String ending(Outcome o) {
        return o.kind() == Outcome.Kind.CONCURRENT_USE ? o.kind().toString() : o.label();
    }

    /** Fails if a run that was pruned ended as no other did, though the search is complete. */
    private void checkNeedless() {
        if (stopped != null || (reduction == Reduction.SLEEP_SETS && bound < Integer.MAX_VALUE)) { // Setup.unchecked.
            return;
        }
        Set<String> found = new HashSet<>();
        outcomes.values().forEach(o -> found.add(ending(o)));
        needless.keySet().removeAll(found);
        needless.forEach((label, prefix) -> {
            throw new AssertionError("the run " + prefix + " was pruned as needless under " + reduction + ", bound " + bound
                    + ", and ends as no other does: " + label + "; the others: " + outcomes.keySet());
        });
    }

    /** Fails if {@code m}, a run foretold to be pruned with no run to expose, wasn't. */
    static void checkForetold(Child at, Made m) {
        if (at.skipped()) {
            return; // It was left out for what it passes over, whatever it does before.
        }
        if (m.shown() != null || !m.children().isEmpty()) {
            throw new AssertionError("the run " + at.prefix() + " was foretold to be pruned: " + m.shown()
                    + ", exposing " + m.children().size()
                    + "; " + (at.atOnce() ? "as it takes " + at.alt() : at.leaf().among().describe(at.leaf())));
        }
    }

    /**
     * Makes the run {@code at}: touches nothing of the search's own tallies, so runs may be made on several threads at
     * once ({@link ParallelSearch}). {@link #configure}, {@link #check} and {@link #recovery} are called on the calling
     * thread.
     */
    Made make(Child at) {
        SearchRun run = searchRun(at);
        Config config = config(run);
        Outcome outcome = Engine.run(program, config);
        Outcome needless = run.wasNeedless() && outcome.kind() != Outcome.Kind.PRUNED ? outcome : null;
        if (needless != null) {
            Expander.Exposed before = exposes(run, at, config);
            return new Made(
                    null, List::of, false, 0, before.children(), before.spinsSkipped(), outcome.steps(), config.stepLimit(),
                    run.shown(), needless);
        }
        if (check != null && outcome.kind() != Outcome.Kind.PRUNED) {
            outcome = check.check(outcome, body -> Engine.run(body, config(searchRun(at))));
        }
        Outcome shown = null;
        boolean wasRecovered = false;
        int byRecovery = 0;
        if (outcome.kind() != Outcome.Kind.PRUNED) {
            shown = outcome;
            if (recovery != null && outcome.kind() == Outcome.Kind.STEP_LIMIT) {
                Recovered r = recovery.apply(outcome);
                byRecovery = r.runs();
                if (r.outcome() != null) {
                    shown = r.outcome();
                    wasRecovered = true;
                }
            }
        }
        Expander.Exposed exposed = exposes(run, at, config);
        return new Made(
                shown, run::races, wasRecovered, byRecovery, exposed.children(), exposed.spinsSkipped(), outcome.steps(),
                config.stepLimit(), run.shown(), null);
    }

    private Expander.Exposed exposes(SearchRun run, Child at, Config config) {
        return rules().expose(run.recorded(), at.way(), config.stepLimit());
    }

    /** The run {@code at} as the search makes it: its choices. */
    private SearchRun searchRun(Child at) {
        return new SearchRun(rules(), at);
    }

    /** What the search leaves out. */
    private Expander rules() {
        return new Expander(
                bound,
                reduction,
                spins,
                foresight != Foresight.OFF && oldestFirst && reduction == Reduction.NEEDED_DEPARTURES,
                finishes);
    }

    /** The configuration of {@code run}: the caller's, with the search's choices, order and no fairness. */
    private Config config(SearchRun run) {
        Config c = configure.apply(new Config(run));
        // No fairness in a bounded search (it would be departures the bound doesn't count), but the caller's pause and
        // spin.
        Engine.Fairness none = new Engine.Fairness(
                Integer.MAX_VALUE,
                Integer.MAX_VALUE,
                Integer.MAX_VALUE,
                c.fairness().maxPause(),
                c.fairness().spin());
        return c.fairness(none).listeningFirst(run).oldestFirst(oldestFirst);
    }

    /** Counts a run the search made, in the order the depth-first search makes them. */
    void merge(Made m) {
        runs++;
        recoveryRuns += m.recoveryRuns();
        spinsSkipped += m.spinsSkipped();
        if (m.shown() == null) {
            pruned++;
            return;
        }
        stepLimit = Math.max(stepLimit, m.stepLimit());
        if (m.recovered()) {
            recovered++;
        }
        Outcome shown = m.shown();
        if (shown.kind() == Outcome.Kind.STEP_LIMIT) {
            stepLimited++;
        } else if (!m.recovered()) {
            mostSteps = Math.max(mostSteps, m.steps());
        }
        if (outcomes.putIfAbsent(shown.label(), shown) == null) {
            counted.add(shown.label());
            schedules.put(shown.label(), shown.schedule());
            races.put(shown.label(), m.raced().get());
        }
        if (until != null && match == null && until.test(shown)) {
            match = shown;
            stop(SOUGHT);
        }
    }

    /** What {@link SearchResult#stopped} says when {@link Search#until} stopped the search. */
    static final String SOUGHT = "the first run sought";

    /**
     * Before the next run the search wants: the limit that stops it (and records it, in {@link #stopped}), or null to
     * go on; and a report of progress, if one is due.
     */
    String limitBeforeRun() {
        if (stopped != null) {
            return stopped;
        }
        if (runs > 0 && Log.due()) {
            Log.say("still searching: " + runs + " runs, " + outcomes.size() + " outcomes");
        }
        if (runs >= maxRuns) {
            stopped = "the limit of " + maxRuns + " runs";
            return stopped;
        }
        if (deadline != Long.MAX_VALUE || progress != null) {
            long now = System.nanoTime();
            if (now >= deadline) {
                stopped = "the time limit of " + maxTime.toMillis() + " ms";
                return stopped;
            }
            if (progress != null && now >= nextProgress) {
                nextProgress = now + progressNanos;
                progress.accept(new Progress(runs, pruned, outcomes.size(), Duration.ofNanos(now - started)));
            }
        }
        return null;
    }

    /** When {@link #limitBeforeRun} next has something to do while no run is counted: the deadline, or a report. */
    long nextCheck() {
        return progress == null ? deadline : Math.min(deadline, nextProgress);
    }

    /** Whether the search may count another run under its {@link Search#maxRuns} limit. */
    boolean underRunLimit() {
        return runs < maxRuns && match == null;
    }

    /** Stops the search for a reason of the caller's (an interrupt), unless a limit already has. */
    void stop(String why) {
        if (stopped == null) {
            stopped = why;
        }
    }

    /**
     * Depth first: {@code at}, then each run it exposes and theirs. In a loop over a stack, as
     * {@link ParallelSearch} walks: a departure's run exposes a run one departure deeper, so a recursion would be as
     * deep as the bound.
     */
    private void explore(Child at) {
        Deque<Child> walk = new ArrayDeque<>();
        walk.push(at);
        while (!walk.isEmpty()) {
            Child next = walk.peek();
            Siblings.Leaf leaf = next.leaf();
            // Before the limits: a run that isn't made needs none, and with only such runs left the search is complete.
            if (next.foretold()) {
                walk.pop();
                EngineStats.FORETOLD.increment();
                if (checksForesight()) {
                    Made m = make(next);
                    checkForetold(next, m);
                    note(next, m);
                }
                continue;
            }
            if (limitBeforeRun() != null) {
                return;
            }
            walk.pop();
            Made m = make(next);
            if (Thread.currentThread().isInterrupted()) {
                // The run was given up, not found to be like another: it says nothing, nor would those after it.
                stop("an interrupt");
                return;
            }
            merge(m);
            note(next, m);
            if (leaf != null) {
                leaf.among().made(leaf, m.did());
            }
            List<Child> children = m.children();
            for (int i = children.size() - 1; i >= 0; i--) {
                walk.push(children.get(i));
            }
        }
    }
}

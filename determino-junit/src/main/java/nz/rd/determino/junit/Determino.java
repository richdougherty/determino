package nz.rd.determino.junit;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import nz.rd.determino.Cluster;
import nz.rd.determino.Sandbox;
import nz.rd.determino.Scenario;
import nz.rd.determino.internal.engine.OwnSteps;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Schedule;
import nz.rd.determino.run.Search;
import nz.rd.determino.run.SearchResult;
import nz.rd.determino.run.Thrown;

/**
 * Checks a {@link Scenario} as a {@link DeterminoTest} does, from a test's own code: the same runs, and on failure the
 * same {@link AssertionError}, with the schedule that replays it. For a scenario built in code (a test framework
 * other than JUnit's extension, a parameterised test, a scenario too unusual for the annotations).
 *
 * <pre>{@code
 * @Test
 * void counterIsSafe() {
 *     Determino.check(Scenario.of(Counter.class, "twoIncrements").edition(Edition.E2026_12_TYPICAL).memoryModel(MemoryModel.X86_64),
 *             Determino.Runs.usual().explore(2).seeds(100));
 * }
 * }</pre>
 *
 * <p>System properties, for a whole build (CI), apply here as they do to every {@link DeterminoTest}:
 * <ul>
 *   <li>{@value #SEEDS}{@code =N}: at least {@code N} {@link Runs#seeds} for every check.
 *   <li>{@value #SEED}{@code =S}: the first seed, in place of each check's {@link Runs#seed}.
 *   <li>{@value #REPLAY}{@code =schedule}: replay this schedule, as a failure printed it (its line breaks as
 *       {@code \n}) or a file that holds it, in place of each check's
 *       runs (select the one test, as with surefire's {@code -Dtest=Class#method}).
 * </ul>
 */
public final class Determino {
    private Determino() {}

    /** The system property that raises every check's {@link Runs#seeds} to at least its value. */
    public static final String SEEDS = nz.rd.determino.internal.engine.SystemProperties.SEEDS;
    /** The system property that replaces every check's {@link Runs#seed}. */
    public static final String SEED = nz.rd.determino.internal.engine.SystemProperties.SEED;
    /** The system property that replays one schedule in place of every check's own runs. */
    public static final String REPLAY = nz.rd.determino.internal.engine.SystemProperties.REPLAY;

    /** {@code Oracle.random}'s probability of a departure at each choice, for the even {@link Runs#seeds}. */
    private static final double[] SWITCH_PROBABILITIES = {0.3, 0.1, 0.03};

    /** {@link OwnSteps}' probability of a departure at each step of the program's own, for the odd {@link Runs#seeds}. */
    private static final double OWN_SWITCH_PROBABILITY = 0.3;

    /** {@link Runs#few}'s limit: seeds are tried until the runs have made this many steps, about a second's worth. */
    static final int FEW_STEPS = 100_000;

    /** {@link Runs#seeds} not given: as many as {@link #FEW_STEPS} allow, or none where {@link Runs#explore} is. */
    static final int UNSAID = -1;

    /** The lines of a failing run's output that its failure shows; the rest are counted. */
    private static final int OUTPUT_LINES = 20;

    /**
     * Which runs a check makes: the usual schedule, or with {@link #explore} every schedule within that many departures
     * of it; then {@link #seeds} random ones (PCT ones with {@link #pct}). It stops at the first phase that fails.
     * {@link #replay} makes one run instead. Immutable; the names are {@link DeterminoTest}'s.
     */
    public static final class Runs {
        private int explore = -1;
        private int maxRuns;
        private Duration maxTime;
        private int threads = 1;
        private int seeds;
        private long seed;
        private int pct;
        private String replay = "";
        /** The other elements of the test's annotation, as its source gives them ({@link DeterminoExtension#others}): a replay needs them. */
        private String others = "";

        private Runs() {}

        private Runs with(Consumer<Runs> change) {
            Runs r = new Runs();
            r.explore = explore;
            r.maxRuns = maxRuns;
            r.maxTime = maxTime;
            r.threads = threads;
            r.seeds = seeds;
            r.seed = seed;
            r.pct = pct;
            r.replay = replay;
            r.others = others;
            change.accept(r);
            return r;
        }

        private static int notNegative(String name, int n) {
            if (n < 0) {
                throw new IllegalArgumentException(name + " = " + n + ": can't be negative");
            }
            return n;
        }

        private static String schedule(String schedule) {
            if (schedule.isBlank()) {
                throw new IllegalArgumentException("replay: no schedule");
            }
            return schedule;
        }

        /** The usual schedule only (each thread runs until it blocks or ends). */
        public static Runs usual() {
            return new Runs();
        }

        /**
         * The usual schedule, then random ones, seeds {@link #seed} on, until the runs have made 100,000 steps: about a
         * second's worth, and the same runs on every machine. What a plain {@link DeterminoTest} makes. With {@link
         * #explore}, only its search.
         */
        public static Runs few() {
            return new Runs().with(r -> r.seeds = UNSAID);
        }

        /** Every schedule within {@code bound} departures of the usual one, in place of the usual run. */
        public Runs explore(int bound) {
            if (bound < 0) {
                throw new IllegalArgumentException("explore " + bound + ": a bound can't be negative");
            }
            return with(r -> r.explore = bound);
        }

        /** Only the run this schedule describes, as a failure printed it. */
        public static Runs replay(String schedule) {
            return usual().replaying(schedule);
        }

        /**
         * Only the run {@code schedule} describes, in place of these runs, which are kept so that the check can say
         * they are not run.
         */
        Runs replaying(String schedule) {
            return with(r -> r.replay = schedule(schedule));
        }

        Runs others(String others) {
            return with(r -> r.others = others);
        }

        /** At most this many runs of {@link #explore}: a search cut short passes on what it saw (0: no limit). */
        public Runs maxRuns(int maxRuns) {
            return with(r -> r.maxRuns = notNegative("maxRuns", maxRuns));
        }

        /** {@link #explore} for at most this long by the host's clock: a search cut short passes on what it saw. */
        public Runs maxTime(Duration maxTime) {
            return with(r -> r.maxTime = maxTime);
        }

        /** Makes {@link #explore}'s runs on this many threads at once, with the same result (0: as many as there are processors). */
        public Runs threads(int threads) {
            return with(r -> r.threads = notNegative("threads", threads));
        }

        /** Then this many random schedules, seeds {@link #seed} on. */
        public Runs seeds(int seeds) {
            return with(r -> r.seeds = notNegative("seeds", seeds));
        }

        /** The first seed of {@link #seeds}. */
        public Runs seed(long seed) {
            return with(r -> r.seed = seed);
        }

        /**
         * {@link #seeds} under PCT ({@code Oracle.pct}) of this depth instead of uniformly random departures: the
         * number of priority changes a run makes, plus one (0: plain random schedules).
         */
        public Runs pct(int depth) {
            return with(r -> r.pct = notNegative("pct", depth));
        }
    }

    /**
     * {@code scenario} with what the {@link DeterminoSettings} of {@code testClass} say, as a {@link DeterminoTest} of
     * that class has them: its packages', then its superclasses', then its own, the nearest winning. For a scenario that
     * something else makes for a test class (another framework's harness, a parameterised test).
     */
    public static Scenario applySettings(Scenario scenario, Class<?> testClass) {
        return DeterminoExtension.settled(scenario, testClass);
    }

    /** {@code scenario}'s usual run, then a few random ones ({@link Runs#few}): fails as {@link #check(Scenario, Runs)} does. */
    public static void check(Scenario scenario) {
        check(scenario, Runs.few());
    }

    /**
     * {@code scenario}'s {@code runs}: fails with an {@link AssertionError} if any doesn't finish (returns, no exception
     * thrown out of the method), or if a thread died of an exception nothing caught, saying what happened in each
     * failing outcome, with the schedule that replays it. What the threads threw is attached: the first as the cause,
     * the rest suppressed.
     *
     * <p>A run that comes back {@code PRUNED} is one the search discarded (a load-buffering promise that no other
     * thread kept): no outcome of the program's, so nothing to fail on, in a search or in a replay alike; but a check
     * whose every run was discarded, or that made none, fails: it saw nothing to pass on. A search's outcomes are each
     * replayed once more, to be shown as the pasteable schedule gives them, with only the departures the failure needs; one that replays as another outcome is
     * judged as found and as replayed, and the failure says so.
     */
    public static void check(Scenario scenario, Runs runs) {
        checked(scenario, runs);
    }

    /** As {@link #check(Scenario, Runs)}: which runs it made, for a test. */
    static String checked(Scenario scenario, Runs runs) {
        return check(new Checked(scenario, scenario::run, scenario::replay, scenario::search, scenario::shrink), runs);
    }

    /** As {@link #check(Scenario, Runs)}, for {@code cluster}'s runs under {@code harness}. */
    public static void check(Cluster cluster, Runs runs, Cluster.Harness harness) {
        check(
                new Checked(
                        cluster,
                        oracle -> cluster.run(oracle, harness),
                        schedule -> cluster.replay(schedule, harness),
                        () -> cluster.search(harness),
                        (failing, fails, maxRuns, maxTime) -> cluster.shrink(failing, fails, maxRuns, maxTime, harness)),
                runs);
    }

    /** What is checked, a scenario or a cluster under its harness: its settings, and how each of its runs is made. */
    private record Checked(
            Sandbox<?> sandbox,
            Function<Oracle, Outcome> run,
            Function<Schedule, Outcome> replay,
            Supplier<Search> search,
            Shrink shrink) {
        /**
         * {@code failed}, or a run with the same outcome and fewer departures from the usual order: a search's runs, and more
         * so a seed's, depart where the failure doesn't need it. As it was where shrinking it finds nothing shorter that replays.
         */
        Outcome shortest(Outcome failed) {
            Schedule schedule = failed.schedule();
            if (failed.clean() || failed.kind() == Outcome.Kind.PRUNED || schedule.departures().size() < 2 || !schedule.assumed().isEmpty()) {
                return failed;
            }
            String label = failed.label();
            try {
                Schedule less = shrink.shrink(schedule, o -> o.label().equals(label), SHRINK_RUNS, SHRINK_TIME).schedule();
                Outcome again = less.departures().size() < schedule.departures().size() ? replay.apply(less) : failed;
                return again.label().equals(label) ? again : failed;
            } catch (IllegalArgumentException e) {
                return failed; // It doesn't replay: said by who found it.
            }
        }
    }

    /** What is spent on shortening one failure's schedule. */
    private static final int SHRINK_RUNS = 500;

    private static final Duration SHRINK_TIME = Duration.ofSeconds(5);

    /** {@code Scenario.shrink}. */
    private interface Shrink {
        Outcome shrink(
                Schedule failing, java.util.function.Predicate<Outcome> fails, int maxRuns, Duration maxTime);
    }

    /** Which runs it made, where none failed. */
    private static String check(Checked it, Runs runs) {
        Findings found = new Findings(runs.others);
        if (runs.explore < 0 && (runs.maxRuns > 0 || runs.maxTime != null)) {
            throw new IllegalArgumentException((runs.maxRuns > 0 ? "maxRuns = " + runs.maxRuns : "maxTime = " + runs.maxTime)
                    + " limits explore's search, and there is none: give explore too");
        }
        String how;
        String property = System.getProperty(REPLAY, "");
        String replay = property.isBlank() ? runs.replay : given(property);
        String mismatch = null;
        String options = it.sandbox().describe();
        int seeds = seedsProperty();
        if (!replay.isBlank()) {
            // Replay makes one run in place of every other: say so when there were others to make.
            if (runs.explore >= 0 || runs.seeds > 0 || seeds > 0) {
                System.err.println("determino: warning: replay is given" + (property.isBlank() ? "" : " in place of the check's runs")
                        + ", so " + (runs.explore >= 0 ? "explore = " + runs.explore : runs.seeds > 0 ? "seeds = " + runs.seeds : "the " + SEEDS + " property's seeds")
                        + " is not run: only the schedule's run is");
            }
            Schedule schedule = Schedule.parse(replay);
            mismatch = it.sandbox().optionsMismatch(schedule);
            how = "Replayed the schedule given in replay" + (mismatch == null ? "" : " (warning: " + mismatch + ")");
            Outcome o = it.replay().apply(schedule);
            if (o.schedule().options() != null) {
                options = o.schedule().options(); // Under the schedule's recorded edition.
            }
            found.add(o, schedule, null);
        } else {
            long choices = -1; // The usual run's, for PCT's expected length.
            long steps = 0;
            if (runs.explore >= 0) {
                // A long search says so as it goes: silence for minutes reads as a hang.
                Search search = it.search().get();
                if (runs.threads != 1) {
                    search.threads(runs.threads);
                }
                SearchResult r = search.bound(runs.explore)
                        .reduction(Reduction.NEEDED_DEPARTURES)
                        .maxRuns(runs.maxRuns > 0 ? runs.maxRuns : Integer.MAX_VALUE)
                        .maxTime(runs.maxTime)
                        .onProgress(
                                Duration.ofSeconds(10),
                                p -> System.err.println("determino: still searching (maxRuns = n or maxTime caps it): " + p))
                        .run();
                for (Outcome searched : r.outcomes().values()) {
                    Outcome replayed = it.replay().apply(r.schedules().get(searched.label()));
                    boolean same = replayed.label().equals(searched.label());
                    // The search's own run is judged, should its replay be another: that would be a bug of determino's or
                    // a program that something outside the run steers, and no reason to pass with a failure found.
                    if (!same) {
                        found.add(searched, null, "\nThe search made this run. Its schedule"
                                + " doesn't replay it: a replay ends " + replayed.kind() + (replayed.label().isBlank() ? "" : " with \"" + replayed.label() + "\"") + ". The schedule:\n\n");
                    }
                    found.add(same ? it.shortest(replayed) : replayed, null, null);
                }
                // Counted as SearchResult.summary() counts them: every run made, and how many of those were
                // pruned (abandoned as equivalent to another, or a promise not kept): no outcome of the program's.
                String scope = "every schedule with at most " + runs.explore + " departure"
                        + (runs.explore == 1 ? "" : "s") + " from the usual order";
                String counts = r.runs() + " run" + (r.runs() == 1 ? "" : "s")
                        + (r.pruned() > 0 ? " (" + r.pruned() + " pruned)" : "");
                how = r.complete()
                        ? "Searched " + scope + ": " + counts
                        : "Stopped at " + r.stopped() + " before trying " + scope + ": " + counts + " so far";
            } else {
                Outcome usual = it.run().apply(Oracle.usual());
                found.add(usual, null, null);
                choices = usual.choices();
                steps = usual.steps();
                how = "Ran the usual schedule";
            }
            seeds = Math.max(Math.max(runs.seeds, 0), seeds);
            // Until the steps run out: a count that is the same on every machine, where a time limit's isn't.
            boolean few = seeds == 0 && runs.seeds == UNSAID && runs.explore < 0 && choices > 0;
            long seed = seedProperty(runs.seed);
            if (runs.pct > 0 && seeds == 0 && runs.seeds != UNSAID) {
                System.err.println("determino: warning: pct = " + runs.pct + " says how seeds' runs are made, and seeds is 0: none is made");
            }
            if ((seeds > 0 || few) && found.failures.isEmpty()) {
                if (runs.pct > 0 && choices < 0) {
                    choices = it.run().apply(Oracle.usual()).choices();
                }
                int tried = 0;
                while (found.failures.isEmpty() && (few ? steps < FEW_STEPS : tried < seeds)) {
                    long n = seed + tried++;
                    Oracle o = runs.pct > 0
                            ? Oracle.pct(n, runs.pct, Math.max(1, choices))
                            : random(n);
                    Outcome made = it.run().apply(o);
                    steps += made.steps();
                    found.add(it.shortest(made), null, null);
                }
                if (tried > 0) {
                    how += ", then " + (runs.pct > 0 ? "PCT (depth " + runs.pct + ")" : "random") + " seed"
                            + (tried == 1 ? " " + seed : "s " + seed + " to " + (seed + tried - 1));
                }
            }
        }
        int stalled = new java.util.LinkedHashSet<>(found.recovered).size();
        String note = found.recovered.isEmpty()
                ? null
                : "Note: " + stalled + (stalled == 1 ? " outcome was" : " outcomes were")
                        + " reached only by assuming that loops which stalled at the step limit are spins: "
                        + String.join("; ", new java.util.LinkedHashSet<>(found.recovered))
                        + ". To make the assumption a rule, declare the loops with spinLoops. To fail on such stalls instead, use"
                        + " with = \"strictStalls\".";
        if (!found.failures.isEmpty()) {
            throw failure(found.failures, note, found.thrown, how, options);
        }
        if (found.aborted.isEmpty()) {
            throw new AssertionError(how + ", and saw no outcome of the program's: every run was discarded, or none was made."
                    + "\nOptions: " + options);
        }
        if (!found.aborted.contains(null)) {
            Throwable first = found.aborted.get(0);
            throw new org.opentest4j.TestAbortedException(first.getMessage(), first);
        }
        if (note != null) {
            System.err.println("determino: " + note); // Passed, but on an assumption: never silently.
        }
        if (mismatch != null) {
            System.err.println("determino: warning: " + mismatch);
        }
        return how;
    }

    /** The random run that the seed {@code n} names, whatever other seeds are tried: the seed itself says its kind. */
    static Oracle random(long n) {
        if (Math.floorMod(n, 2) == 1) {
            return new OwnSteps(n, OWN_SWITCH_PROBABILITY);
        }
        return Oracle.random(n, SWITCH_PROBABILITIES[Math.floorMod(n / 2, SWITCH_PROBABILITIES.length)]);
    }

    /** {@value #REPLAY}'s schedule: its text, on one line or as it is, or a file's that holds it. */
    private static String given(String property) {
        try {
            return nz.rd.determino.internal.engine.ScheduleArgument.text(property);
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("-D" + REPLAY + "=" + property + ": can't read it: " + e.getMessage(), e);
        }
    }

    /**
     * {@value #SEEDS}, as a number of seeds: {@code -Ddetermino.seeds=abc} is refused, naming the property, not read
     * as 0 in silence (as {@code Integer.getInteger} would).
     */
    static int seedsProperty() {
        String value = System.getProperty(SEEDS, "").strip();
        int seeds = 0;
        if (!value.isEmpty()) {
            try {
                seeds = Integer.parseInt(value);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("-D" + SEEDS + "=" + value + ": the number of seeds to add to every check, not that");
            }
        }
        if (seeds < 0) {
            throw new IllegalArgumentException("-D" + SEEDS + "=" + seeds + ": a number of seeds can't be negative");
        }
        return seeds;
    }

    /** {@value #SEED}, as the first seed, or {@code usual}'s: refused as {@link #seedsProperty} refuses a malformed value. */
    static long seedProperty(long usual) {
        String value = System.getProperty(SEED, "").strip();
        if (value.isEmpty()) {
            return usual;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("-D" + SEED + "=" + value + ": the first seed, a whole number, not that");
        }
    }

    /** The scopes that a refusal says to bring inside, in {@code Scenario}'s words. */
    private static final java.util.regex.Pattern BRING_INSIDE = java.util.regex.Pattern.compile(
            "treat\\(Treatment\\." + nz.rd.determino.Treatment.UNDER_TEST.name() + ", \"([^\"]+)\"\\)");

    /** What a refusal says to do, as the annotation says it: the refusal's words are {@code Scenario}'s. */
    private static String asAnnotation(Outcome o) {
        java.util.regex.Matcher m = BRING_INSIDE.matcher(o.kind() == Outcome.Kind.UNSUPPORTED && o.detail() != null ? o.detail() : "");
        if (!m.find()) {
            return "";
        }
        String treat = "(treat = \"" + m.group(1) + "=" + nz.rd.determino.Treatment.UNDER_TEST.name() + "\")";
        return "\nIn a JUnit test: @DeterminoTest" + treat + ", or @DeterminoSettings" + treat + " on the class";
    }

    /** What a check's runs came to. */
    private static final class Findings {
        /** What JUnit's {@code Assumptions} throw: a run that ends with it is skipped, not failed. */
        private static final String ABORTED = "org.opentest4j.TestAbortedException";

        /** Each failing outcome, said in full. */
        final List<String> failures = new ArrayList<>();

        /** What the failing runs' threads threw: copies, with their stacks. */
        final List<Throwable> thrown = new ArrayList<>();

        /** The labels of outcomes reached by an assumption about loops that stalled. */
        final List<String> recovered = new ArrayList<>();

        /** Per run that wasn't pruned: the assumption of JUnit's that ended it, or null. */
        final List<Thrown> aborted = new ArrayList<>();

        private final String others;

        Findings(String others) {
            this.others = others;
        }

        /**
         * One run's. It fails if it didn't finish, or if a thread died of an exception nothing caught (an assertion that
         * failed on a thread of the test's own), though the run went on and finished. {@code given}: the schedule it
         * replayed, or null. {@code unreplayed}: in place of the line that says to replay its schedule, or null.
         */
        void add(Outcome o, Schedule given, String unreplayed) {
            if (!o.assumed().isEmpty()) {
                recovered.add("\"" + o.label() + "\"");
            }
            if (o.kind() == Outcome.Kind.PRUNED) {
                return; // A pruned run is one the search discarded: no outcome of the program's.
            }
            boolean assumption = o.kind() == Outcome.Kind.THREW
                    && o.thrown() != null
                    && o.thrown().className().equals(ABORTED)
                    && o.uncaught().isEmpty();
            aborted.add(assumption ? o.thrown() : null);
            if (assumption) {
                return; // An assumption that failed (JUnit's Assumptions): not a failure; the test is skipped if every run was.
            }
            if (o.clean()) {
                return;
            }
            List<String> output = o.output();
            String shown = String.join("\n  ", output.subList(0, Math.min(output.size(), OUTPUT_LINES)))
                    + (output.size() > OUTPUT_LINES ? "\n  … " + (output.size() - OUTPUT_LINES) + " more" : "");
            StringBuilder uncaught = new StringBuilder();
            for (Thrown t : o.uncaught()) {
                uncaught.append(uncaught.isEmpty() ? "" : "\n")
                        .append("thread \"")
                        .append(t.thread())
                        .append("\" died of an uncaught ")
                        .append(t);
            }
            String kind = o.kind() == Outcome.Kind.FINISHED
                    ? "FINISHED, but " + uncaught
                    : o.kind() == Outcome.Kind.EXITED
                            // A test that ends well, by exit: the method did not return, so the check can't pass it.
                            ? "EXITED: the test's body called System.exit (" + o.detail() + "), so it did not return"
                                    + (uncaught.isEmpty() ? "" : "\n" + uncaught)
                            : o.kind()
                                    + (o.detail() == null ? "" : ": " + o.detail() + asAnnotation(o))
                                    + (uncaught.isEmpty() ? "" : "\n" + uncaught);
            // A replay that diverged holds the departures it took before it stopped: the schedule to show is the one given.
            boolean diverged = o.kind() == Outcome.Kind.DIVERGED && given != null;
            failures.add(kind
                    + (output.isEmpty() ? "" : "\noutput:\n  " + shown)
                    + (o.stall() == null ? "" : "\n" + o.stall())
                    + (unreplayed != null ? unreplayed : diverged ? "\nThe schedule given no longer fits the program as it is:\n\n" : "\nReplay it with:\n\n")
                    + textBlock((diverged ? given : o.schedule()).text(), others));
            if (o.thrown() != null) {
                thrown.add(o.thrown());
            }
            thrown.addAll(o.uncaught());
        }
    }

    /**
     * The check's failure: every failing outcome said, and what their threads threw attached, with the stacks that
     * give its line: the first as the cause, the others suppressed. {@code note} (or null), what else the runs
     * assumed, follows them but isn't one.
     */
    static AssertionError failure(
            List<String> failures, String note, List<Throwable> thrown, String how, String options) {
        int n = failures.size();
        StringBuilder m = new StringBuilder(
                how + ", and found " + n + " failing outcome" + (n == 1 ? "" : "s") + ".\nOptions: " + options);
        for (int i = 0; i < n; i++) {
            m.append("\n\n")
                    .append(n == 1 ? "" : "Failing outcome " + (i + 1) + " of " + n + ":\n")
                    .append(failures.get(i));
        }
        if (note != null) {
            m.append("\n\n").append(note);
        }
        AssertionError e = new AssertionError(m.toString(), thrown.isEmpty() ? null : thrown.get(0));
        for (Throwable t : thrown.subList(Math.min(1, thrown.size()), thrown.size())) {
            e.addSuppressed(t);
        }
        return e;
    }

    /**
     * {@code schedule}'s text as an annotation with a Java text block, ready to paste: each line indented, a tab
     * before a description (in text written before {@code Schedule.text()} used spaces) made spaces, and backslashes and
     * triple quotes escaped. {@code others}: the annotation's other elements, which the schedule needs.
     */
    static String textBlock(String schedule, String others) {
        StringBuilder sb = new StringBuilder("    @DeterminoTest(" + others + "replay = \"\"\"\n");
        for (String line : schedule.strip().split("\\R")) {
            sb.append("        ")
                    .append(line.replace("\\", "\\\\")
                            .replace("\"\"\"", "\\\"\"\"")
                            .replace("\t# ", "    # "))
                    .append('\n');
        }
        return sb.append("        \"\"\")").toString();
    }
}

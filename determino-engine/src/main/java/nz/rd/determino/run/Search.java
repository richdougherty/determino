package nz.rd.determino.run;

import java.time.Duration;
import java.util.function.Consumer;
import java.util.function.Predicate;
import nz.rd.determino.internal.engine.Explorer;

/**
 * A search of a program's runs being set up: {@code Scenario.search()} makes it, {@link #run} makes the runs. By default: no
 * bound, {@link Reduction#NEEDED_DEPARTURES} with a bound and {@link Reduction#SLEEP_SETS} without one, no limit on runs or
 * time, and nothing reported while it runs.
 */
public final class Search {
    private final Explorer.Setup setup;

    Search(Explorer.Setup setup) {
        this.setup = setup;
    }

    /** The most departures from the usual order a run may have. */
    public Search bound(int bound) {
        setup.bound(bound);
        return this;
    }

    /** Which runs to leave out as equivalent to one the search makes. */
    public Search reduction(Reduction reduction) {
        setup.reduction(reduction);
        return this;
    }

    /**
     * Where to depart among a thread's repeated steps ({@link Spins}): by default {@link Spins#FIBONACCI}; set
     * {@link Spins#EVERY} where an outcome may depend on exactly how many times a loop went round.
     */
    public Search spins(Spins spins) {
        setup.spins(spins);
        return this;
    }

    /** Stops the search after this many runs; it is then not {@link SearchResult#complete}. */
    public Search maxRuns(int maxRuns) {
        setup.maxRuns(maxRuns);
        return this;
    }

    /** Stops the search once it has taken this long by the host's clock; it is then not {@link SearchResult#complete}. */
    public Search maxTime(Duration maxTime) {
        setup.maxTime(maxTime);
        return this;
    }

    /**
     * Stops the search at the first run, in the order it makes them, whose outcome {@code wanted} holds for (the outcome as
     * counted: of a run that stalled and was finished under an assumption, the finished one), and gives that run in
     * {@link SearchResult#sought}. For a question of whether <em>some</em> run within the bound gives an outcome: the
     * search makes only the runs up to the first that does. The result is then not {@link SearchResult#complete}, and
     * its outcomes are those of the runs made. If no run does, the search goes on to its end (or a limit) as
     * without it.
     *
     * <pre>{@code
     * Optional<Outcome> weak = scenario.search().bound(3).until(o -> o.label().equals("0 0")).run().sought();
     * }</pre>
     */
    public Search until(Predicate<Outcome> wanted) {
        setup.until(wanted);
        return this;
    }

    /**
     * Calls {@code progress} every two seconds while the search runs, on the thread that called {@link #run} (one
     * call at a time, whatever {@link #threads} is).
     */
    public Search onProgress(Consumer<Progress> progress) {
        setup.onProgress(progress);
        return this;
    }

    /** As {@link #onProgress(Consumer)}, at an interval of the caller's. */
    public Search onProgress(Duration every, Consumer<Progress> progress) {
        setup.onProgress(every, progress);
        return this;
    }

    /**
     * Makes runs on {@code n} worker threads at once; 1, the default, makes them one at a time on the calling thread; 0 or
     * less, as many as {@link Runtime#availableProcessors()}. Runs are independent (each is made from scratch), and the
     * result is merged in the order the depth-first search makes them, whatever order they end in: a search that completes
     * gives the result it gives on one thread (the same outcomes in the same order, each with the same schedule, outcome and
     * races, and the same counts), and so does one stopped by {@link #maxRuns}, which counts the same first runs in
     * depth-first order; a few runs past the limit may be made and left out. A search stopped by {@link #maxTime} reports
     * every run finished by then, including those still being made when time ran out and any finished ahead of the
     * depth-first order, so its runs are not always the first ones in that order; an interrupt of the calling thread stops
     * it the same way. What is shared between runs from outside them (a recording) has to be safe to use from several
     * threads.
     */
    public Search threads(int n) {
        setup.threads(n);
        return this;
    }

    /** Makes the runs. */
    public SearchResult run() {
        return setup.run();
    }
}

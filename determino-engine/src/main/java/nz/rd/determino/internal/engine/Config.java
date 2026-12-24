package nz.rd.determino.internal.engine;

import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Schedule;

/**
 * How a run is made. Build one with {@link #Config(Oracle)} and change it with the methods below, each of which
 * returns a new config.
 *
 * <p>Each setting is read by the accessor of its name and changed by the method of the same name, which
 * returns a new config; {@link #listening} and {@link #listeningFirst} add to {@link #listeners()}.
 *
 * <p>Get one from a {@code Scenario}, or change one it gives: its constructor may take more in any release.
 *
 * @param oracle makes every choice of the run
 * @param fairness how long an enabled agent may be passed over, and how time passes for a spinner
 * @param stepLimit the run ends as {@code STEP_LIMIT} after this many steps
 * @param listeners see every step, in this order
 * @param oldestFirst the usual order of the threads behind the running one: true (the default), as they were
 *     started; false, the one that ran most recently first, under which
 *     {@link Reduction#NEEDED_DEPARTURES} may miss outcomes
 * @param timeLimit the run ends as {@code TIME_LIMIT} once the virtual clock passes this many nanoseconds
 *     ({@link Engine#NEVER}: no limit)
 * @param busyTime false (the default) if time passes only when nothing else can step (see
 *     {@link #busyTime(boolean)})
 * @param spinWaits where a thread is only waiting (see {@link #spinWaits(java.util.function.Predicate)});
 *     null for nowhere
 * @param holding steps that may not be taken yet (see {@link #holding(Engine.Hold)}); null for none
 * @param loops how much of each thread's loops spin detection follows (see {@link #loops(Engine.Loops)})
 * @param options the options the run is made under, described on one line by whoever made the config (the sandbox's
 *     {@code describe()}); the run's {@link Schedule#options()}. Null for none said
 * @param edition the dated set of defaults the run is made under, as text ({@code 2026-12-typical}); the run's
 *     {@link Schedule#edition()}. Null for none said
 */
public record Config(
        Oracle oracle,
        Engine.Fairness fairness,
        long stepLimit,
        List<Engine.Listener> listeners,
        boolean oldestFirst,
        long timeLimit,
        boolean busyTime,
        java.util.function.Predicate<Op> spinWaits,
        Engine.Hold holding,
        Engine.Loops loops,
        String options,
        String edition) {
    /**
     * {@code oracle} with the defaults: {@link Engine.Fairness#DEFAULT} (or none, for a replay of a schedule made without:
     * {@link Steering#unfair}), at most a million steps, no listeners, oldest
     * thread first, no time limit, time passing only when nothing else can step, no waiting places and no hold.
     */
    public Config(Oracle oracle) {
        this(
                oracle,
                Steering.of(oracle).unfair() ? Engine.Fairness.NONE : Engine.Fairness.DEFAULT,
                1_000_000,
                List.of(),
                true,
                Engine.NEVER,
                false,
                null,
                null,
                Engine.Loops.DEFAULT,
                null,
                null);
    }

    public Config listening(Engine.Listener l) {
        List<Engine.Listener> all = new ArrayList<>(listeners);
        all.add(l);
        return with(c -> c.listeners = all);
    }

    /**
     * As {@link #listening}, ahead of the listeners there are: it sees each step before they have acted on it. The
     * same config if {@code l} is one already, wherever it is, so it hears each step once.
     */
    public Config listeningFirst(Engine.Listener l) {
        if (listeners.contains(l)) {
            return this;
        }
        List<Engine.Listener> all = new ArrayList<>(listeners);
        all.add(0, l);
        return with(c -> c.listeners = all);
    }

    public Config fairness(Engine.Fairness f) {
        return with(c -> c.fairness = f);
    }

    Config oldestFirst(boolean on) {
        return with(c -> c.oldestFirst = on);
    }

    /** Ends the run as {@code TIME_LIMIT} once the virtual clock passes {@code nanos}: for a program that may wait for ever. */
    public Config timeLimit(long nanos) {
        return with(c -> c.timeLimit = nanos);
    }

    /**
     * Whether time may pass while something could still run. On, moving the clock on ahead of a thread that could
     * run (by {@link Engine.Fairness#maxPause} at most) is a departure, which a search can try. Off (the default), time
     * passes only when nothing can step, so a timeout never fires while there is work to do, and a sleeping thread
     * wakes only once every other thread has done what it can. On, a search can find a timeout that the work it waits
     * for would otherwise always beat.
     */
    public Config busyTime(boolean on) {
        return with(c -> c.busyTime = on);
    }

    /**
     * Where a thread is only waiting (spinning), by the steps it takes there ({@link Op}): each such step is a pause
     * ({@link Ctx#pause}), so the thread stands aside and lets the others, and the clock, go first. For a spin loop
     * the engine can't recognise itself: a spin hint ({@code Thread.onSpinWait}), a yield, and a loop that only reads
     * are recognised already. The sandbox's {@code spinWaits(String...)} sets it.
     */
    public Config spinWaits(java.util.function.Predicate<Op> where) {
        return with(c -> c.spinWaits = where);
    }

    public Config stepLimit(long steps) {
        return with(c -> c.stepLimit = steps);
    }

    /**
     * Steps that may not be taken yet, for reasons of the caller's own (an order it wants between two events): see
     * {@link Engine.Hold}. A held thread counts as blocked, so this works with any oracle: the usual run under the
     * constraint, random runs under it, a search of every run within a bound that satisfies it.
     */
    public Config holding(Engine.Hold h) {
        return with(c -> c.holding = h);
    }

    /**
     * How deep spin detection follows each thread's loops, and how many values they carry it compares
     * ({@link Engine.Loops}). Past either limit, a loop is never taken for a spin that it would otherwise be.
     */
    public Config loops(Engine.Loops l) {
        return with(c -> c.loops = java.util.Objects.requireNonNull(l));
    }

    /** The run made under options described as {@code description} (see {@link #options()}), which its schedule carries. */
    public Config options(String description) {
        return with(c -> c.options = description);
    }

    /** The run made under the edition {@code text} names (see {@link #edition()}), which its schedule records. */
    public Config edition(String text) {
        return with(c -> c.edition = text);
    }

    /** This config with one setting changed. */
    private Config with(java.util.function.Consumer<Change> change) {
        Change c = new Change();
        change.accept(c);
        return new Config(
                c.oracle,
                c.fairness,
                c.stepLimit,
                c.listeners,
                c.oldestFirst,
                c.timeLimit,
                c.busyTime,
                c.spinWaits,
                c.holding,
                c.loops,
                c.options,
                c.edition);
    }

    /** The settings of this config, for {@link #with} to change one of. */
    private final class Change {
        Oracle oracle = Config.this.oracle;
        Engine.Fairness fairness = Config.this.fairness;
        long stepLimit = Config.this.stepLimit;
        List<Engine.Listener> listeners = Config.this.listeners;
        boolean oldestFirst = Config.this.oldestFirst;
        long timeLimit = Config.this.timeLimit;
        boolean busyTime = Config.this.busyTime;
        java.util.function.Predicate<Op> spinWaits = Config.this.spinWaits;
        Engine.Hold holding = Config.this.holding;
        Engine.Loops loops = Config.this.loops;
        String options = Config.this.options;
        String edition = Config.this.edition;
    }
}

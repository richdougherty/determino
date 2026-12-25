package nz.rd.determino.internal.engine;

import static nz.rd.determino.internal.engine.SystemProperties.INTERNAL_SPINS_BEFORE_PARK;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Outcome;

/**
 * A thread of the program: an agent whose steps are its code's, run on a host thread of its own (its carrier) and
 * only while it holds the baton. Its {@link Ctx} is what that code calls. Its id is its path in the spawn tree, the
 * same whatever the schedule.
 *
 * <p>Besides its pending step and guard it keeps whether it stands aside from a spin ({@link #pause}): until a step
 * disturbs what it looked at, or the spinners have their turn ({@link SpinTurn}), it can't step. Which loops are
 * spins is its {@link SpinDetector}'s to say.
 */
final class ProgramThread extends Engine.Agent implements Ctx {
    /** {@link Engine}'s supplier of the blocked threads as this one sees them, for listeners; made when first asked. */
    java.util.function.Supplier<java.util.List<Choice.View>> blockedViews;

    /** The engine, for {@link Engine#of}. */
    final Engine engine;

    private final Body body;
    /** The host thread it runs on; null until it first holds the baton. */
    Thread carrier;
    /** With a reused carrier ({@link Carrier}): counted down when this thread's code has left it. */
    CountDownLatch ended;

    /** Set when the baton is handed to it; cleared when it takes it. */
    volatile boolean go;

    Op pending;
    BooleanSupplier guard;
    long deadline = Engine.NEVER;
    private int children;
    boolean done;
    final boolean daemon;
    /** The stack its program asked for, in bytes: counts where it is larger than {@link Carrier#STACK}. */
    private long stack;
    /** Its age, for the usual order: its place in the spawn tree (see {@link AgentOrder#age}), not when it was spawned. */
    final int[] age;

    boolean inStandAside;
    /** The machine agent whose step this thread is about to take in its place ({@link Ctx#stepFor}). */
    Engine.Internal instead;
    /** Set while the op depends on what the guard last looked at ({@link Ctx#await(Supplier, BooleanSupplier, long)}). */
    Supplier<Op> pendingNow;
    /**
     * Has taken a {@link Ctx#pause} step and not stepped since: what it looked at before pausing, as an op that
     * uses each of those things and {@link SpinTurn#SPINNING}. It can't step until something conflicts with that.
     */
    Op standing;
    /** While standing aside: a step that conflicts with {@link #standing} has been taken; the spinners have had a turn. */
    boolean disturbed, turned;
    /** How many pauses in a row ended with nothing changed for this thread, and it changing nothing. */
    int quiet;

    /** Which of its loops are spins. */
    final SpinDetector spins;

    /** Its first step touches nothing, but isn't local: whoever looks at what threads are doing sees whether it was taken. */
    private static final Op BEGIN = Op.use("begin", new Op.Unsaid("begin"));

    ProgramThread(Engine engine, String id, String name, Body body, boolean daemon) {
        super(id, name, Engine.Rank.THREAD);
        this.engine = engine;
        this.age = AgentOrder.age(id);
        this.daemon = daemon;
        this.body = body;
        this.pending = BEGIN;
        this.spins = new SpinDetector(this, engine);
    }

    /** What {@link #pending} last composed, of which op and what the thread stands aside on: the same again, not a new one. */
    private Op composedOf, composedWith, composed;

    /** The step it waits to take: as asked of its op now, as a hold declares it, and with what it stands aside on. */
    @Override
    Op pending() {
        Op op = pendingNow == null ? pending : pendingNow.get();
        Engine.Hold holding = engine.config.holding();
        if (holding != null) {
            op = holding.declares(name, op);
        }
        // What can let a thread standing aside go on is a change to what it looked at: its step says so.
        if (standing == null) {
            return op;
        }
        // Asked several times a step (who is enabled, whose turn it is): composed once per op and standing.
        if (op != composedOf || standing != composedWith) {
            composed = op.and(standing);
            composedOf = op;
            composedWith = standing;
        }
        return composed;
    }

    /** Whether {@link #pending()} is {@link #pending} as it is, joined with {@link #standing}: no one's code to ask. */
    boolean pendsPlainly() {
        return pendingNow == null && engine.config.holding() == null;
    }

    /** Its op as its code gave it, without what a hold or standing aside add: never null, {@link #BEGIN} before its first. */
    Op op() {
        return pendingNow == null ? pending : pendingNow.get();
    }

    @Override
    boolean enabled() {
        Engine.Hold holding = engine.config.holding();
        return !done
                && (standing == null || disturbed || turned)
                && (guard == null || engine.now >= deadline || asked(guard))
                && (holding == null || holding.held(name, op()) == null);
    }

    /**
     * What {@code guard} says. In a run that is no run of the program ({@link Engine.Spi#discardIf}) it may throw, as it
     * reads what was guessed: that ends the run as any other end of it would, and is no failure of the caller's.
     */
    private boolean asked(BooleanSupplier guard) {
        try {
            return guard.getAsBoolean();
        } catch (RuntimeException | Error e) {
            if (!Engine.signal(e) && engine.spi.discards()) {
                engine.finish(Outcome.Kind.PRUNED, null);
            }
            throw e;
        }
    }

    /** Why it is held where it stands, if it is (and would otherwise be able to step). */
    String held() {
        Engine.Hold holding = engine.config.holding();
        return done || holding == null ? null : holding.held(name, op());
    }

    /** What the threads that keep the run going are to each other: see {@link #end}. */
    private static final Object LIVES = Op.sentinel("who keeps the run going");

    /**
     * Its last step, as things stand now: asked anew each time, since what the end of a thread does goes by who else is
     * still there.
     * <ul>
     *   <li>The end of the last thread that isn't a daemon, with daemons still going, ends the run: nothing a daemon would
     *       have done after it happens, so it commutes with none of that.
     *   <li>With other threads that keep the run going, and daemons: whichever of them ends last ends the run, so their
     *       ends don't commute with each other.
     *   <li>With no daemon it doesn't matter who ends last. (A daemon started later is there when the last ends, and that
     *       end touches anything.) A daemon's own end stops nobody.
     * </ul>
     */
    private Op end() {
        if (ends == null) {
            Op end = Op.change(Engine.END, "thread " + id);
            ends = new Op[] {end, end.using(LIVES), end.changing(LIVES), end.changing(Op.ANYTHING)};
        }
        if (daemon) {
            return ends[0];
        }
        boolean daemons = false;
        boolean others = false;
        for (ProgramThread t : engine.unfinished) {
            if (t != this && !t.done) {
                daemons |= t.daemon;
                others |= !t.daemon;
            }
        }
        return !daemons ? ends[1] : others ? ends[2] : ends[3];
    }

    /** {@link #end}'s answers, made when first asked: it is asked several times a step. */
    private Op[] ends;

    /** What its carrier runs: waits for the baton, runs its code, and takes its last step. */
    void main() {
        Carrier on = Thread.currentThread() instanceof Carrier c ? c : null;
        if (on != null) {
            on.carries(this);
        } else {
            Engine.CURRENT.set(this);
        }
        try {
            awaitGo();
            body.run(this);
            await(this::end, null, Engine.NEVER);
            engine.ended(this);
            engine.dispatch(this);
        } catch (Engine.Abort a) {
            // the run is over
        } catch (Throwable t) {
            if (nz.rd.determino.internal.engine.SystemProperties.flag(
                    nz.rd.determino.internal.engine.SystemProperties.DEBUG_STACK_TRACES, false)) {
                t.printStackTrace();
            }
            try {
                // A step of its own, which touches anything: it ends the run, and what the other threads
                // would have done after it doesn't happen, so a search keeps the runs where they do it first.
                step(Op.change("throw", Op.ANYTHING));
                engine.thrown = ThrownCopy.of(t, name, engine.spi.frames);
                // The copy's text, which guards what the program's getMessage() does: the throwable's own could throw
                // again here, and the run would never be ended.
                engine.finish(Outcome.Kind.THREW, name + ": " + engine.thrown);
            } catch (Engine.Abort a) {
                // as above
            }
        } finally {
            // The carrier carries no thread of a run until it carries the next one.
            if (on != null) {
                on.leaves();
            } else {
                Engine.CURRENT.remove();
            }
        }
    }

    /** Hands it the baton: starts its carrier the first time, wakes it after. */
    void resume() {
        go = true;
        if (carrier == null) {
            // Inheriting nothing: copying the passing thread's inheritable thread-locals would call the program's
            // childValue here, mid-handover, on no thread of the run's (a run's thread gets what its Thread got).
            if (Carrier.REUSE) {
                ended = new CountDownLatch(1);
                engine.carrierComes();
                Supplier<CountDownLatch> left = () -> {
                    ended.countDown();
                    return engine.carrierLeaves();
                };
                // The carrier is the thread's before it runs: the thread may step and be resumed before this returns.
                Carrier c = Carrier.take(daemon, engine.lane, stack);
                carrier = c;
                c.go("determino-" + id, this::main, left);
                return;
            }
            carrier = new Thread(null, this::main, "determino-" + id, Math.max(stack, Carrier.STACK), false);
            // As the guest thread is: code that makes a Thread inherits its daemon status from the thread it is on.
            carrier.setDaemon(daemon);
            carrier.start();
        } else {
            nz.rd.determino.internal.engine.EngineStats.HAND_OFFS.increment();
            LockSupport.unpark(carrier);
        }
    }

    /**
     * How many turns to spin for the baton before parking: {@code determino.internal.spinsBeforePark}, read once; 0 (no
     * spin) by default. The baton often comes back at once (the thread that took it steps once or twice and hands it
     * on), and a spin can catch that without a park and an unpark, but measured on one machine only a spin of about
     * 200 µs (20,000 turns) paid, at 1.5 times the CPU, and 2,000 turns gained nothing. Applies only while the run's threads
     * fit the processors: with more carriers than cores, a spinning one takes the baton holder's time.
     */
    static final int SPINS_BEFORE_PARK = (int) SystemProperties.number(INTERNAL_SPINS_BEFORE_PARK, 0);

    /** {@link #SPINS_BEFORE_PARK}, or 0 where the run's threads outnumber the processors. */
    private int spinsBeforePark() {
        return SPINS_BEFORE_PARK == 0
                        || engine.threads.size() > Runtime.getRuntime().availableProcessors()
                ? 0
                : SPINS_BEFORE_PARK;
    }

    /**
     * On its own carrier: waits for the baton, parked with the engine as blocker (which tells the watchdog it waits
     * for the baton); unwinds if the run ends meanwhile.
     */
    void awaitGo() {
        int spins = 0;
        int budget = spinsBeforePark();
        while (!go) {
            if (engine.aborted) {
                throw new Engine.Abort();
            }
            // With a spin set (SPINS_BEFORE_PARK), the baton may come back within it, without a park and an unpark
            // (two syscalls, several microseconds); a thread that really has to wait parks.
            if (spins++ < budget) {
                Thread.onSpinWait();
                continue;
            }
            LockSupport.park(engine);
        }
        go = false;
        if (engine.aborted) {
            throw new Engine.Abort();
        }
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public void step(Op op) {
        await(op, null, Engine.NEVER);
    }

    @Override
    public void stepFor(Engine.Internal agent) {
        instead = agent;
        Op nothingLeft = Op.local("nothing left of " + agent.id);
        try {
            await(() -> agent.enabled() ? agent.pending() : nothingLeft, null, Engine.NEVER);
            if (agent.enabled()) {
                agent.step(engine.spi);
            }
        } finally {
            instead = null;
        }
    }

    @Override
    public void pause(Op op) {
        // Counted before the step: what the step is depends on nothing but what this thread has done.
        quiet = spins.changed() || disturbed ? 0 : quiet + 1;
        Op aside = spins.lookedAt(op);
        spins.pausing(true);
        try {
            step(aside);
        } finally {
            spins.pausing(false);
        }
        standAside(aside);
    }

    /**
     * Waits, here, until something {@code lookedAt} uses is changed or the spinners have their turn. Here and not
     * at the thread's next step, wherever that is: it may be inside a lock of the JDK's own that the thread has
     * since taken for real, with the next thread to want it blocked where the engine can't see.
     */
    private void standAside(Op lookedAt) {
        spins.forget();
        disturbed = false;
        turned = false;
        standing = lookedAt;
        engine.standers++;
        pending = new Op("go on from", lookedAt.target(), false, lookedAt.site(), lookedAt.also());
        inStandAside = true;
        try {
            await(() -> disturbed || turned, Engine.NEVER);
        } finally {
            inStandAside = false;
        }
        spins.forget();
    }

    @Override
    public void loop(Object site) {
        spins.loop(site, false, "loop");
    }

    @Override
    public void spin(Object site) {
        spins.loop(site, true, "spin (by a rule)");
    }

    @Override
    public void work(Object site) {
        spins.work(site);
    }

    /** The run's choices when {@link #unsteppedRound()} last counted, and its rounds since then. */
    private long roundsAt = -1;

    private long rounds;

    @Override
    public long unsteppedRound() {
        long choices = engine().choices();
        if (choices != roundsAt) {
            roundsAt = choices;
            rounds = 0;
        }
        return ++rounds;
    }

    @Override
    public void counting() {
        spins.counting();
    }

    @Override
    public void counted(Object site) {
        spins.counted(site);
    }

    @Override
    public void carry(long bits) {
        spins.carry(bits);
    }

    @Override
    public void carry(Object value) {
        spins.carry(value);
    }

    @Override
    public void carried(Object site) {
        spins.carried(site);
    }

    @Override
    public void unchanged() {
        spins.unchanged();
        engine.changedNothing(this);
    }

    @Override
    public void onlyOrdered() {
        spins.onlyOrdered();
        engine.changedNothing(this);
    }

    @Override
    public long tookLock() {
        return spins.tookLock();
    }

    @Override
    public void letLockGo(long took) {
        spins.letLockGo(took);
    }

    @Override
    public boolean await(Op op, BooleanSupplier guard, long deadline) {
        this.pending = op;
        return await(guard, deadline);
    }

    @Override
    public boolean await(Supplier<Op> op, BooleanSupplier guard, long deadline) {
        this.pendingNow = op;
        return await(guard, deadline);
    }

    private boolean await(BooleanSupplier guard, long deadline) {
        this.guard = guard;
        this.deadline = deadline;
        engine.dispatch(this);
        boolean ready;
        try {
            ready = guard == null || asked(guard); // The caller's guard: its failure is the caller's.
        } catch (RuntimeException | Error e) {
            if (Engine.signal(e)) {
                throw e;
            }
            throw engine.fail(e);
        }
        Op taken = op();
        this.pending = taken;
        this.pendingNow = null;
        this.guard = null;
        this.deadline = Engine.NEVER;
        if (standing != null) {
            standing = null;
            engine.standers--;
        }
        java.util.function.Predicate<Op> waitingAt = engine.config.spinWaits();
        if (!inStandAside
                && waitingAt != null
                && taken.target() != Op.ANYTHING
                && !taken.what().equals(Engine.END)
                && waiting(taken)) {
            // Where the scenario says a thread is only waiting: having stepped there it stands aside, as after a
            // pause, until what it looked at changes or the spinners' turn comes.
            quiet = spins.changed() || disturbed ? 0 : quiet + 1;
            standAside(Op.local("waiting")
                    .using(SpinTurn.SPINNING)
                    .and(spins.looks())
                    .and(taken.target() == null ? Op.local("") : Op.use("", taken.target())));
            return ready;
        }
        spins.stepped(taken);
        return ready;
    }

    /** Whether the scenario's {@code spinWaits} rule says this step is a wait: the caller's code, its failure too. */
    private boolean waiting(Op taken) {
        try {
            return engine.config.spinWaits().test(taken);
        } catch (RuntimeException | Error e) {
            if (Engine.signal(e)) {
                throw e;
            }
            throw engine.fail(e);
        }
    }

    @Override
    public int choose(String what, List<String> options, double departProbability) {
        return engine.resolve(this, what, options, departProbability, null);
    }

    @Override
    public int chooseWeighted(String what, List<String> options, List<Double> weights) {
        return engine.resolve(this, what, options, Choice.Resolve.departure(weights), List.copyOf(weights));
    }

    @Override
    public String nextChild() {
        return id + "." + children;
    }

    @Override
    public Ctx spawn(String name, Body body) {
        return spawn(name, body, false);
    }

    @Override
    public Ctx spawn(String name, Body body, boolean daemon) {
        String childId = id + "." + children++;
        ProgramThread child = new ProgramThread(engine, childId, name == null ? childId : name, body, daemon);
        engine.add(child);
        return child;
    }

    @Override
    public void asksForStack(long bytes) {
        stack = bytes;
    }

    @Override
    public boolean ended(Ctx other) {
        return ((ProgramThread) other).done;
    }

    @Override
    public Op blockedOn(Ctx other) {
        ProgramThread t = (ProgramThread) other;
        return t.done || t.guard == null || t.guard.getAsBoolean() ? null : t.pending();
    }

    @Override
    public StackTraceElement[] stackOf(Ctx other) {
        ProgramThread t = (ProgramThread) other;
        return t.done || t.carrier == null ? new StackTraceElement[0] : t.carrier.getStackTrace();
    }

    @Override
    public boolean timed(Ctx other) {
        return ((ProgramThread) other).deadline != Engine.NEVER;
    }

    @Override
    public long now() {
        return engine.now;
    }

    @Override
    public void emit(String text) {
        if (!engine.aborted) { // A killed thread unwinding through the guest's own handlers prints nothing that counts.
            engine.output.add(text);
        }
    }

    @Override
    public Engine.Spi engine() {
        return engine.spi;
    }

    @Override
    public String toString() {
        return name;
    }
}

package nz.rd.determino.internal.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Schedule;
import nz.rd.determino.run.Stepper;
import nz.rd.determino.run.Thrown;

/**
 * The deterministic core, knowing nothing of Java: agents, each with a pending {@link Op} and a guard saying
 * whether it can step, and a loop that asks an {@link Oracle} which enabled agent steps next.
 *
 * <p>An agent is anything whose steps the program doesn't order against everyone else's. Threads are agents (code,
 * run on a carrier, one at a time, handing a baton on). So are the things a machine does on its own time
 * ({@link Internal}): a store buffer letting a write reach memory, the clock moving on. Whoever holds the baton runs
 * the loop, so an internal agent's step costs no thread switch.
 *
 * <p>{@link #run} is the entry point, and this class holds the types the layers above use (the {@link Spi}, the
 * agent ranks, the bounds of a run). One engine makes one run: it keeps the run's state, takes its steps, makes
 * its choices and records its end. The rest is in parts that each hold the engine: the
 * program's threads and their spin detection (ProgramThread, SpinDetector), the usual order (AgentOrder), the clock
 * and the spinners' turn (Clock, SpinTurn), the Spi (RunSpi), the host's watchdog (Watchdog) and the report of a run
 * that stalled (StallReport).
 */
public final class Engine {
    /**
     * Has {@code fresh} run on a carrier before each thread it carries, on that carrier: the layer that knows what a
     * thread can leave in its host thread (thread-locals) clears it there, so that a run finds a carrier as new.
     */
    public static void beforeCarrierIsReused(Runnable fresh) {
        Carrier.beforeReuse = fresh;
    }

    /** A deadline that never comes. Times in the engine are nanoseconds of the run's virtual clock, from 0 at its start. */
    public static final long NEVER = Long.MAX_VALUE;

    /** What a thread's last step is called: after it the thread never steps again. */
    static final String END = "end";

    /** Where an agent comes in the usual order: before the running thread, among the threads, or after them all. */
    public enum Rank {
        EAGER,
        THREAD,
        LAZY
    }

    /**
     * A constraint from outside the program on when a step may be taken. A thread whose next step is held can't
     * step: it is blocked, like a thread waiting for a lock, and not passed over by whoever chooses, which is what
     * lets a constraint be combined with any oracle and keeps a search's reduction sound with no new argument.
     * For that the ops have to say so: what lets a held step go must conflict with it ({@link #declares}).
     */
    public interface Hold {
        /**
         * Why this thread may not take this step yet, or null if it may. Also asked of a machine's agent, by its name
         * ("buffer of t.0", a thread's store buffer): one held is not enabled, and a thread that takes the agent's
         * step in its place ({@link Ctx#stepFor}, a thread draining its own buffer) still may. A hold on a machine's
         * agent declares nothing, so it is for a run driven by hand ({@code Script}), not a search. The run's schedule
         * records over which choices it held one ({@link Schedule.Hold}), and a replay holds it over the same.
         */
        String held(String thread, Op op);

        /**
         * The op as the engine should see it: a step that is held, or could come to be, also uses what it waits for,
         * and a step that lets held ones go also changes that.
         */
        default Op declares(String thread, Op op) {
            return op;
        }
    }

    /** Sees every step, decided or not. May throw {@link Prune}. */
    public interface Listener {
        void onStep(Choice.View agent);

        /** As {@link #onStep(Choice.View)}, for a listener that also wants the threads that can't step now (worked out when asked). */
        default void onStep(Choice.View agent, Supplier<List<Choice.View>> blocked) {
            onStep(agent);
        }

        /** What the thread that stepped last touches with no step ({@link Spi#unseen}). */
        default void unseen(Op touches) {}
    }

    /**
     * The bounds that keep a run plausible, in one place: how many choices in a row an enabled agent may be passed
     * over before it steps regardless (not a choice: it follows from the run so far). For a thread that is an OS
     * timeslice; for a store buffer, that a store reaches memory in the end; for the clock, that time passes for a
     * spinner. {@code maxPause}: how far the clock moves in one step while some thread could run. {@code spin}: how
     * long one turn of spinning takes (see {@link Ctx#pause}); a thread that spins on with nothing changing for it
     * takes twice as long each turn after its first thousand or so, never past the next deadline (and with no deadline, no longer than
     * {@code maxPause}), so that a spin for a time a minute away is tens of turns and not millions.
     */
    public record Fairness(int threadPatience, int eagerPatience, int lazyPatience, long maxPause, long spin) {
        public static final Fairness NONE =
                new Fairness(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, 1_000_000, 1_000);
        public static final Fairness DEFAULT = new Fairness(20_000, 16, 1_000, 1_000_000, 1_000);

        /** Whether nobody is ever overdue: a search's runs, and those of a schedule that says so ({@link Schedule#unfair}). */
        boolean none() {
            return threadPatience == Integer.MAX_VALUE
                    && eagerPatience == Integer.MAX_VALUE
                    && lazyPatience == Integer.MAX_VALUE;
        }

        int patience(Rank rank) {
            return switch (rank) {
                case EAGER -> eagerPatience;
                case THREAD -> threadPatience;
                case LAZY -> lazyPatience;
            };
        }
    }

    /**
     * How much of each thread's loops spin detection follows ({@link Ctx#loop}, {@link Ctx#carried}). {@code depth}:
     * how many loops deep (past that, the outermost is forgotten, and is taken for entered again at its next
     * back-edge). {@code carried}: how many values a loop's turn may carry ({@link Ctx#carry}), its own and those of
     * the loops inside it, before they are no longer compared. Either limit only makes fewer loops spins: a loop
     * deeper than {@code depth} around the innermost, or whose own values run past {@code carried}, is never taken
     * for one, and spins round it may then go on to the step limit.
     */
    public record Loops(int depth, int carried) {
        public static final Loops DEFAULT = new Loops(4, 256);

        public Loops {
            if (depth < 1) {
                throw new IllegalArgumentException("loop depth " + depth + ": must be at least 1");
            }
            if (carried < 0) {
                throw new IllegalArgumentException("carried values " + carried + ": must be at least 0");
            }
        }
    }

    /**
     * A loop's site that can say how a rule names its loop ({@code pkg.Class#method[n]}), for the report of a run
     * that stalled, and how the scenario's rules treat it. Its {@code toString} is still the site as ops have it.
     */
    public interface LoopSite {
        /** The rule that names this loop and no other in its method: {@code pkg.Class#method[n]}. */
        String rule();

        /** The rule that names it by its line ({@code pkg.Class#method:line}), for people. */
        default String lineRule() {
            return rule();
        }

        /** Whether a scenario's rule decides how this loop is treated (and spin detection doesn't). */
        default boolean ruled() {
            return false;
        }

        /**
         * Whether detection is aggressive here: a turn that changes only locations no other thread has read since the
         * loop began counts as a turn that changed nothing, and what loops inside it carry doesn't count.
         */
        default boolean aggressive() {
            return false;
        }
    }

    /** Thrown by an oracle or a listener to abandon a run a search has no use for. */
    static final class Prune extends RuntimeException {
        Prune() {
            super(null, null, false, false);
        }
    }

    /** A strict replay met a choice its schedule doesn't fit. */
    public static final class Diverged extends RuntimeException {
        public Diverged(String message) {
            super(message, null, false, false);
        }
    }

    /**
     * The engine as the layer above it sees it from inside a run: a service provider interface, for the code that
     * builds a machine on the engine (determino-core's sandbox), not for tests. It may change in any release. A thread of the run reaches it
     * through {@link Ctx#engine()}; code the thread calls without a {@link Ctx} at hand finds the thread with
     * {@link Engine#current()}. One per run.
     */
    public interface Spi {
        /**
         * Attaches the layer's own state for the run (its machine), for its hooks to find with {@link #service}.
         * One service per type; attaching another of the same type replaces it.
         */
        <T> void attach(Class<T> type, T service);

        /** The service attached as {@code type}, or null if there is none. */
        <T> T service(Class<T> type);

        /**
         * How the layer's frames are told from the program's, for the stacks the engine shows: what a thread threw
         * ({@link Thrown}), and where a thread blocked outside the run's control. By default only the engine's own
         * frames are the sandbox's.
         */
        void frames(Frames frames);

        /** Adds an agent the machine runs on its own time (a store buffer, a link). */
        void add(Internal agent);

        /** The run's virtual time, in nanoseconds from its start. */
        long now();

        /** Choices made so far in this run, as {@link Outcome#choices()} counts them. */
        long choices();

        /** Steps made so far in this run, as {@link Outcome#steps()} counts them: the same as before, and no other thread has run since. */
        long steps();

        /**
         * The calling thread is busy with no step, on its way to a limit of its own that ends the run if it gets there
         * (a loop the machine counts round): the host's watchdog takes this for progress, as it takes a step.
         */
        void busy();

        /**
         * The calling thread has done something since its last step that touches what {@code touches} does, though it took
         * no step for it: a lock taken unseen as it was free, which another run may find held. A search doesn't branch on
         * it, but mustn't take the thread's steps for all it did.
         */
        void unseen(Op touches);

        /** Threads of this run may share what no step tells of: a search doesn't foretell one run from another ({@link Siblings}). */
        void sharesUnseen();

        /** Whether a search asks which of this run's steps go with which, so that {@link #uses} is worth telling: the same all run long. */
        boolean asksUses();

        /**
         * The thread that steps has used this too, in a way that is no step but may end the run by what another thread's use
         * was: runs that differ in the order of the two aren't one run to a search that leaves out what others show. Unlike
         * {@link #unseen}, it doesn't race with a step that was passed over.
         */
        void uses(Op touches);

        /** Whether the run has ended and its threads are unwinding. */
        boolean over();

        /**
         * A handler of the program's has caught {@code e}. Throws it again if it is what unwinds the threads of a run that
         * has ended: a program that catches everything in a loop would go round it for ever, on a processor of its own.
         */
        void caught(Throwable e);

        /**
         * A thread stops where it stands, as its process dying would stop it: no more of its code runs, not even a
         * finally block. To everyone else it has ended. If it is the calling thread, this never returns.
         */
        void kill(Ctx thread);

        /** Ends the run from its running thread, as {@code kind}: never returns. */
        void fail(Outcome.Kind kind, String detail);

        /**
         * Ends the run from its running thread as {@link Outcome.Kind#EXITED}: the program gave {@code status} to
         * {@code System.exit} ({@link Outcome#exitStatus}). Never returns.
         */
        void exit(int status);

        /**
         * Ends the run from a thread that isn't one of its own (the host, or a thread the run didn't start): what
         * {@link #fail} does, without unwinding the caller.
         */
        void endFromOutside(Outcome.Kind kind, String detail);

        /**
         * A check made when the run ends: if it says so, the run was not an execution of the program (a model let a
         * step assume something that then didn't happen) and ends {@code PRUNED} whatever else it did.
         */
        void discardIf(BooleanSupplier notARun);

        /**
         * The calling thread, which the program calls {@code thread}, is dying of {@code t}, which nothing in the
         * program caught, and the run goes on (as a JVM goes on when a thread other than main dies so). The outcome
         * keeps a copy ({@link Outcome#uncaught}), made here, on the dying thread, while the program's code in
         * {@code t} can still run.
         */
        void uncaught(String thread, Throwable t);

        /**
         * Output not yet emitted, which a run that is stopped where its threads are (a deadlock, a limit) has shown all the
         * same: asked once, as such a run ends.
         */
        void outputPending(java.util.function.Supplier<List<String>> lines);

        /**
         * Runs {@code action} on the host once the run is over and {@link Engine#run} has waited for its threads, with
         * whether the run left nothing behind: every thread that ran the program's code has left it (none still
         * unwinding, blocked outside the run's control, or abandoned), and no code of the program's was found running on a
         * thread the run didn't start. What the layer above gives back for another run (its classes) it gives back only then.
         */
        void whenOver(java.util.function.Consumer<Boolean> action);
    }

    /**
     * How the layer above tells its own frames, and the engine's, from the program's: for the stacks the engine
     * shows. See {@link Spi#frames}.
     */
    public interface Frames {
        /**
         * Whether {@code frame} is the engine's or the layer's, not the program's: taken out of a stack, and where a
         * stack read from the top down stops being the program's.
         */
        boolean ours(StackTraceElement frame);

        /** Whether {@code frame} is the program's but not one to show (code the layer added to the program's own classes). */
        default boolean hidden(StackTraceElement frame) {
            return false;
        }

        /** A class's name as the program knows it. */
        default String name(String className) {
            return className;
        }

        /** A method's name as the program knows it. */
        default String method(String methodName) {
            return methodName;
        }

        /**
         * What the layer says of a thread found running while the run takes no step, from its stack (top first): code
         * of the program's that takes no steps, where a loop that waits for another thread spins unseen. Null for
         * nothing to say.
         */
        default String running(StackTraceElement[] stack) {
            return null;
        }

        /**
         * What the thread {@code id} waits to do, where the layer can say it better than {@code step} does (who has the
         * lock), as it goes on from "waits to"; else null. Asked of each thread in turn as a run ends in a deadlock.
         */
        default String waitsTo(String id, Op step) {
            return null;
        }

        /** Whether {@code site}, where a step is ({@link Op#site}), is in the JDK's code, not the program's. */
        default boolean inTheJdk(String site) {
            return false;
        }

        /**
         * Whether the thread {@code id}, before {@code step}, doesn't keep the run from having finished, now that nothing
         * can step. A layer whose program was a test that has returned says so of the threads that it left waiting, which
         * nothing waits for there. Asked of each thread but the daemons.
         */
        default boolean idle(String id, Op step) {
            return false;
        }

        /**
         * The virtual time from which the run has finished as soon as every thread but the daemons is {@link #idle}, though
         * a timer of theirs would still go off: a periodic task that nobody cancelled would go on for ever.
         */
        default long idleUntil() {
            return NEVER;
        }

        /**
         * The run is about to finish because every thread but the daemons is {@link #idle}. Whether the layer has let one
         * of them go on, which waited for just this: the run goes on then.
         */
        default boolean goesOn() {
            return false;
        }

        /** Only the engine's own frames (those of the classes that run a run, and their nested classes') are the sandbox's. */
        Frames ENGINE = frame -> Engine.runs(frame.getClassName());
    }

    /**
     * Anything that takes steps: a program's thread, or a machine's {@link Internal} agent. What the usual order and
     * fairness keep for each: its steps, how long it has been passed over, and whether it was enabled at the last look.
     */
    abstract static class Agent {
        final String id;
        final String name;
        final Rank rank;
        long steps;
        int waited;
        /** Whether it would have been overdue, if the oracle hadn't kept it waiting ({@link Steering#keeps}). */
        boolean kept;

        int resolves;
        boolean wasEnabled;
        /**
         * Whether it can step only when no agent before it in the order can (the clock, where time passes only when
         * nothing else happens): then it isn't asked while one can.
         */
        boolean onlyWhenQuiet;
        /** An eager agent that has arrived and not been passed since: ahead of every thread. */
        boolean fresh;
        /** What a view of it keeps. Made once, not with each view. */
        final Stack frames;

        Agent(String id, String name, Rank rank) {
            this.id = id;
            this.name = name;
            this.rank = rank;
            this.frames = new Stack(this);
        }

        abstract Op pending();

        abstract boolean enabled();

        public String id() {
            return id;
        }
    }

    /** An agent with no code of its own: the engine runs its step inline. */
    public abstract static class Internal extends Agent {
        protected Internal(String id, Rank rank) {
            super(id, id, rank);
        }

        @Override
        protected abstract Op pending();

        @Override
        protected abstract boolean enabled();

        protected abstract void step(Spi engine);

        /**
         * The thread this agent acts for, if it is part of that thread's processor (its store buffer): a step of it
         * changes nothing that thread reads, as a thread sees its own stores, so it does not disturb that thread's spin.
         * Null if it acts for nobody.
         */
        protected Ctx processorOf() {
            return null;
        }

        /**
         * Whether it will never step again, nor wait to: the run then forgets it. Asked after it steps, and when a
         * thread ends. False by default, which costs a look at it at every step of the run.
         */
        protected boolean over() {
            return false;
        }

        /**
         * When this agent's next step falls due, if it waits for the clock (a message still on the wire): the clock
         * moves toward it as toward a thread's deadline. {@link #NEVER} if it waits for nothing timed.
         */
        protected long due() {
            return NEVER;
        }
    }

    /** The classes that run a run, whose frames are the engine's own ({@link Frames#ENGINE}). */
    private static final java.util.Set<String> RUNNING = java.util.Set.of(
            Engine.class.getName(),
            ProgramThread.class.getName(),
            SpinDetector.class.getName(),
            AgentOrder.class.getName(),
            Clock.class.getName(),
            SpinTurn.class.getName(),
            RunSpi.class.getName(),
            StallReport.class.getName(),
            Views.class.getName());

    /** Whether {@code className} is one of the classes that run a run, or nested in one. */
    static boolean runs(String className) {
        int nested = className.indexOf('$');
        return RUNNING.contains(nested < 0 ? className : className.substring(0, nested));
    }

    /** Unwinds a carrier once the run is over. */
    static final class Abort extends Error {
        /** More handlers than are met in a row, each throwing it on: past this many, one is catching its own throw. */
        private static final int IN_A_ROW = 1_000;
        /** More reports than one handler makes of what it catches: one for each entry in the exception table that leads to it. */
        private static final int REPORTS = 256;

        /** How many times it was reported caught; back to none after {@link #REPORTS} were let pass. */
        private int caught;

        Abort() {
            super(null, null, false, false);
        }

        /**
         * A handler of the program's has caught it: goes on, past the handler. But the one javac makes for a {@code
         * synchronized} block covers itself, and would catch it again for ever: that is let run, and throws it on at its end.
         * If another swallows it meanwhile, the thread's next step throws a new one.
         */
        void throwOn() {
            if (++caught <= IN_A_ROW) {
                throw this;
            }
            if (caught == IN_A_ROW + REPORTS) {
                caught = 0;
            }
        }
    }

    /**
     * {@link Schedule#ENGINE}, which is read from a file, so read here: before any run, on the thread that asks for one.
     * First read by a run as it ended, on the program's thread, it could be cut short by that end, and no schedule could be made
     * in the JVM again.
     */
    private static final String VERSION = Schedule.ENGINE;

    private static final Making MAKING = Making.it();

    /** The run's thread each carrier is running ({@link #current}). */
    static final ThreadLocal<Ctx> CURRENT = new ThreadLocal<>();

    // ---- the run: its configuration, its parts, and its state ----

    final Config config;
    /**
     * The run's threads. Written by whoever holds the baton (a thread spawning), and copied by the host when it ends
     * the run ({@link #end}, the watchdog): a copy on write, so the host's copy is never torn by a spawn.
     */
    final List<ProgramThread> threads = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** Those of {@link #threads} still to end, for what goes over them at every step: only the baton's holder looks. */
    final List<ProgramThread> unfinished = new ArrayList<>();
    /** Whether an agent has ended since {@link #unfinished} and {@link #order} last dropped those that have. */
    private boolean someEnded;
    /** Every agent that may step yet, in the usual order. */
    final AgentOrder order;

    final Clock clock;
    final SpinTurn turn;
    final RunSpi spi = new RunSpi(this);
    final Watchdog watchdog = new Watchdog(this);
    /** Every location some thread's loop counts on, or changes in an aggressive loop: steps that touch one are watched. */
    final java.util.Set<Object> watched = new java.util.HashSet<>();

    // Synchronized: the host copies both when it ends a run from outside (the watchdog), while the run's thread may
    // be adding to them. An ArrayList copied mid-add can give a null where the element was to be.
    final List<String> output = java.util.Collections.synchronizedList(new ArrayList<>());
    private final List<Schedule.Departure> departures = java.util.Collections.synchronizedList(new ArrayList<>());
    /** Made without fairness, and the same run so far as one made with it: {@link #pick} watches for where they part. */
    private boolean watchFair;
    /** They have parted: the run's schedule says so ({@link Schedule#unfair}). */
    private volatile boolean unfair;
    /** What the oracle asks for besides its choices. */
    private final Steering steering;
    /** {@link Steering#keptPatience}, or 0. */
    private final int keptPatience;

    /**
     * What fairness chose, and how many departures the run had made by then: they aren't departures of a run made with
     * fairness, but a run that has kept a thread waiting past its patience is replayed without, so they are of that one.
     * Kept only for an oracle that may ({@link #keptPatience}), until it does; then null.
     */
    private List<Fair> fairly;

    private record Fair(int after, Schedule.Departure departure) {}
    /** The machine's agents held back, and the record of it; null if nothing can be. */
    private final MachineHolds holds;
    /** Counted down when the run has an outcome. */
    final CountDownLatch ended = new CountDownLatch(1);
    /** Counted down once the run has ended and the last of its carriers has left it: what the host waits for. */
    final CountDownLatch over = new CountDownLatch(1);
    /** The run's carriers now. */
    private final Carriers carriers = new Carriers(ended, over);

    /**
     * How many carriers are a run's, and what the last to leave counts down once the run has ended. Apart from the engine,
     * which it doesn't refer to: a carrier holds only this as it leaves, so when the last has left, none that left before it
     * holds the run, wherever it was stopped.
     */
    private record Carriers(java.util.concurrent.atomic.AtomicInteger now, CountDownLatch ended, CountDownLatch over) implements Runnable {
        Carriers(CountDownLatch ended, CountDownLatch over) {
            this(new java.util.concurrent.atomic.AtomicInteger(), ended, over);
        }

        /** One has left. */
        @Override
        public void run() {
            if (now.decrementAndGet() == 0 && ended.getCount() == 0) {
                over.countDown();
            }
        }
    }

    /** A carrier is given a thread of this run. */
    void carrierComes() {
        carriers.now.incrementAndGet();
    }

    /** For a carrier that has left its thread to run once it holds nothing of the run: it has left the run too. */
    Runnable carrierLeaves() {
        return carriers;
    }

    /** The run's virtual time ({@link Spi#now}). */
    long now;
    /** How many threads stand aside. */
    int standers;

    long steps;
    /** A hash of the steps so far ({@link Outcome#traceHash}). */
    private long trace;

    long choices;
    /** The agent that stepped last; whether its step was a departure. */
    Agent last;

    private boolean departed;
    /** The agent just chosen as the oracle saw it; null if there was no choice. */
    private Choice.View shown;

    volatile boolean aborted;
    volatile Outcome outcome;
    /** For {@code THREW}: a copy of what the thread threw, set just before the run ends. */
    Thrown thrown;
    /** For a run that stalled: the report, made just before the run ends ({@link Outcome#stall}, {@link Outcome#stallRules}). */
    private StallReport stall;

    private Engine(Config config) {
        this.config = config.oracle() instanceof Listener l
                ? config.listeningFirst(l)
                : config; // An oracle that listens sees every step.
        steering = Steering.of(this.config.oracle());
        if (this.config.oracle() instanceof OwnSteps own) {
            own.of(() -> spi.frames);
        }
        List<Schedule.Hold> replayed = steering.holds();
        holds = this.config.holding() == null && replayed.isEmpty()
                ? null
                : new MachineHolds(this.config.holding(), replayed, this::at);
        order = new AgentOrder(this.config.oldestFirst(), holds);
        order.add(turn = new SpinTurn(this));
        order.add(clock = new Clock(this));
        watchFair = this.config.fairness().none();
        keptPatience = watchFair ? 0 : steering.keptPatience();
        fairly = keptPatience > 0 ? new ArrayList<>() : null;
    }

    /**
     * Runs {@code main} as the run's first thread (id {@code t}, name {@code main}) under {@code config}, and returns
     * how the run ended. The calling thread only waits: every thread of the run has a carrier of its own.
     *
     * @throws IllegalStateException if no step is taken for several seconds with nothing to explain it (an engine
     *     bug, or code that loops for real without a step); the run is ended first
     */
    public static Outcome run(Body main, Config config) {
        nz.rd.determino.internal.engine.EngineStats.RUNS.increment();
        ACTIVE_RUNS.incrementAndGet();
        LAST_START = System.nanoTime();
        Engine e = null;
        Lane lane = Lane.enter();
        try {
            e = new Engine(config);
            e.lane = lane;
            ProgramThread first = new ProgramThread(e, "t", "main", main, false);
            e.add(first);
            try {
                e.dispatch(null);
            } catch (Abort a) {
                // ended before any thread ran
            }
            e.watchdog.await();
            if (e.failure != null) {
                // The run's own code threw: the caller's to see, not an outcome of the program's.
                if (e.failure instanceof RuntimeException r) {
                    throw r;
                }
                throw (Error) e.failure;
            }
            return e.outcome;
        } finally {
            if (e != null) {
                for (ProgramThread t : e.threads) {
                    t.frames.of = null;
                }
            }
            lane.leave();
            ACTIVE_RUNS.decrementAndGet();
        }
    }

    /** The host threads this run uses. */
    Lane lane;

    /** Runs in progress ({@link #run} entered and not left), and when the last one began, for {@link #runsFlow}. */
    private static final java.util.concurrent.atomic.AtomicInteger ACTIVE_RUNS =
            new java.util.concurrent.atomic.AtomicInteger();

    private static volatile long LAST_START;

    /**
     * Whether runs are still coming, so an idle carrier ({@link Carrier}) should wait for the next one's threads: one
     * is in progress (it may start threads yet, and a stalled one is re-run with an assumption made), or one began
     * within {@link Carrier#IDLE_NANOS} (a search's runs follow each other closely).
     */
    static boolean runsFlow(long now) {
        return ACTIVE_RUNS.get() > 0 || now - LAST_START < Carrier.IDLE_NANOS;
    }

    /**
     * The thread of a run that the calling carrier is running, or null on any other thread. Part of the {@link Spi}:
     * how the layer's hooks, called from the program's code, find the run they are in.
     */
    public static Ctx current() {
        return Thread.currentThread() instanceof Carrier c ? c.current : CURRENT.get();
    }

    /** Whether the caller runs on a carrier, whose thread-locals hold nothing of the engine's. */
    public static boolean onCarrier() {
        return Thread.currentThread() instanceof Carrier;
    }

    /** The id of the agent that takes the spinning threads' turn ({@link SpinTurn}). */
    public static final String SPIN = SpinTurn.ID;

    /** The engine that runs {@code thread}. */
    public static Engine of(Ctx thread) {
        return ((ProgramThread) thread).engine;
    }

    /** What the run has printed so far, for {@link Stepper}: read by the host only while the run is parked at a choice. */
    public List<String> outputSoFar() {
        return List.copyOf(output);
    }

    /** The run, as {@link Ctx#engine} gives it, for a thread that isn't one of its own. */
    public Spi spi() {
        return spi;
    }

    /** Says that the run waits for the host to answer, or no longer does: the watchdog doesn't take that for a stall. */
    public void waitingForHost(boolean waiting) {
        watchdog.waitingForHost(waiting);
    }

    /** What an oracle or a listener throws to abandon the run: it ends {@code PRUNED}. */
    public static RuntimeException prune() {
        return new Prune();
    }

    /** Adds a thread, just made, to the run. */
    void add(ProgramThread thread) {
        threads.add(thread);
        unfinished.add(thread);
        order.addThread(thread);
        if (!thread.daemon) {
            for (Listener l : config.listeners()) {
                if (l instanceof SearchRun search) {
                    search.keepsAlive(thread.id);
                }
            }
        }
    }

    /** {@code thread} never steps again: it has ended, or been killed. */
    void ended(ProgramThread thread) {
        thread.done = true;
        someEnded = true;
    }

    // ---- the loop: whoever holds the baton decides who steps, until it is a thread other than itself ----

    /**
     * Takes steps until {@code self}, the thread holding the baton (null for the host, before the first thread
     * runs), is chosen, and returns then; if another thread is chosen, hands it the baton and waits to be chosen
     * again. An internal agent chosen steps here, on the caller's carrier. Ends the run when nothing can step or a
     * limit is passed.
     */
    void dispatch(ProgramThread self) {
        while (true) {
            if (aborted) {
                throw new Abort();
            }
            if (someEnded) {
                someEnded = false;
                unfinished.removeIf(t -> t.done);
                order.dropEnded();
            }
            boolean live = false;
            for (ProgramThread t : unfinished) {
                if (!t.done && !t.daemon) {
                    live = true;
                    break;
                }
            }
            if (!live) {
                finish(Outcome.Kind.FINISHED, null); // Daemon threads don't keep a program alive.
            }
            List<Agent> enabled;
            try {
                enabled = order.enabled(); // The order's own code (a hold) is the caller's, as the oracle is.
            } catch (RuntimeException | Error e) {
                if (signal(e)) {
                    throw e;
                }
                throw fail(e);
            }
            if (enabled.isEmpty()) {
                endStuck(); // Unless a thread can go on now.
                continue;
            }
            if (now >= spi.frames.idleUntil() && onlyIdle(enabled)) {
                if (spi.frames.goesOn()) {
                    continue;
                }
                finish(Outcome.Kind.FINISHED, null);
            }
            nz.rd.determino.internal.engine.EngineStats.STEPS.increment();
            if (++steps > config.stepLimit()) {
                stall = StallReport.of(this, Outcome.Kind.STEP_LIMIT);
                finish(Outcome.Kind.STEP_LIMIT, null);
            }
            if (now > config.timeLimit()) {
                stall = StallReport.of(this, Outcome.Kind.TIME_LIMIT);
                finish(Outcome.Kind.TIME_LIMIT, "the clock passed " + config.timeLimit() / 1_000_000 + " ms");
            }
            Agent chosen;
            try {
                chosen = pick(enabled, self);
                if (!woken.isEmpty()) {
                    woken.clear();
                }
                if (standers > 0 && !(chosen instanceof SpinTurn)) { // A turn is not a change to what anyone looked at.
                    disturb(chosen);
                }
                traced(chosen);
                chosen.steps++;
                chosen.resolves = 0;
                last = chosen;
                order.stepped(chosen, departed);
                if (!config.listeners().isEmpty()) {
                    Choice.View v = shown != null ? shown : view(chosen, self);
                    for (Listener l : config.listeners()) {
                        try {
                            l.onStep(v, blockedOf(self));
                        } catch (RuntimeException | Error e) {
                            if (signal(e)) {
                                throw e;
                            }
                            throw fail(e);
                        }
                    }
                }
            } catch (Prune p) {
                finish(Outcome.Kind.PRUNED, null);
                return;
            } catch (Diverged d) {
                finish(Outcome.Kind.DIVERGED, d.getMessage());
                return;
            }
            if (chosen instanceof Internal i) {
                i.step(spi);
                someEnded |= i.over();
                continue;
            }
            if (chosen == self) {
                return;
            }
            // Read before the baton goes: once it has, the thread that holds it may kill this one, and this carrier,
            // seeing itself ended, would return into its own code and run on beside it.
            boolean ending = self == null || self.done;
            ((ProgramThread) chosen).resume();
            if (ending) {
                return;
            }
            self.awaitGo();
            return;
        }
    }

    private boolean idle(ProgramThread t) {
        return t.held() == null && spi.frames.idle(t.id, t.op()); // A script that holds one has to let it go.
    }

    /** Whether no thread can step, only what the machine does by itself (time passes), and all but the daemons are idle. */
    private boolean onlyIdle(List<Agent> enabled) {
        for (Agent a : enabled) {
            if (a instanceof ProgramThread) {
                return false;
            }
        }
        for (ProgramThread t : unfinished) {
            if (!t.done && !t.daemon && !idle(t)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Nothing can step: the run has finished, if only daemon threads and idle ones are left, or else it is deadlocked.
     * Returns if one that was idle can go on now.
     */
    private void endStuck() {
        boolean allDone = true;
        StringBuilder waiting = new StringBuilder();
        StringBuilder daemons = new StringBuilder();
        // By age, not as they were spawned: one deadlock is one outcome, whichever of two parents spawned first.
        List<ProgramThread> byAge = new ArrayList<>(threads);
        byAge.sort((a, b) -> AgentOrder.elder(a.age, b.age));
        for (ProgramThread t : byAge) {
            if (!t.done) {
                allDone &= t.daemon || idle(t);
                // The daemon threads too: what the others wait for may be waiting there (a virtual thread, a
                // pool's worker).
                StringBuilder to = t.daemon ? daemons : waiting;
                String held = t.held();
                String said = held != null || t.carrier == null ? null : spi.frames.waitsTo(t.id, t.op());
                to.append(to.length() == 0 ? "" : "; ")
                        .append(t.name)
                        .append(held == null ? " waits to " : " is held before it can ")
                        .append(said != null ? said : t.pending())
                        .append(held == null ? "" : " (" + held + ")");
            }
        }
        if (daemons.length() > 0) {
            waiting.append("; and daemon threads: ").append(daemons);
        }
        if (allDone && spi.frames.goesOn()) {
            return;
        }
        finish(allDone ? Outcome.Kind.FINISHED : Outcome.Kind.DEADLOCK, allDone ? null : waiting.toString());
    }

    /** A thread that stands aside can go on once something it looked at may have changed: as {@code chosen}'s step may. */
    private void disturb(Agent chosen) {
        Op op = chosen.pending();
        for (ProgramThread t : unfinished) {
            if (t.standing != null
                    && !t.disturbed
                    && t != chosen
                    && !ownProcessor(chosen, t)
                    && op.disturbs(t.standing)) {
                t.disturbed = true;
                woken.add(t);
            }
        }
    }

    /** The threads standing aside that the last step let go on ({@link #disturb}). */
    private final List<ProgramThread> woken = new ArrayList<>();

    /**
     * The step {@code taker} has just taken changed nothing after all ({@link Ctx#unchanged}): those it let go on stand
     * aside again. None has stepped since, as {@code taker} holds the baton. Else two threads that spin on a compare-and-set
     * would each let the other go on, for ever, and nobody younger would step.
     */
    void changedNothing(ProgramThread taker) {
        if (last == taker && !woken.isEmpty()) {
            for (ProgramThread t : woken) {
                t.disturbed = false;
            }
            woken.clear();
        }
    }

    /** Whether {@code agent} is part of {@code thread}'s own processor (its store buffer). */
    private static boolean ownProcessor(Agent agent, ProgramThread thread) {
        return agent instanceof Internal i && i.processorOf() == thread;
    }

    // ---- choices: fairness, then the oracle; each departure recorded ----

    /** Who of {@code enabled} steps: an agent overdue by {@link Fairness}, or the oracle's choice. */
    private Agent pick(List<Agent> enabled, ProgramThread self) {
        Agent chosen = enabled.get(0);
        departed = false;
        shown = null;
        if (enabled.size() > 1) {
            int n = enabled.size();
            Agent overdue = keptPatience > 0 ? overdueUnlessKept(enabled) : overdue(config.fairness(), enabled);
            // Whom a run with fairness would take here, while this one, made without, is still the same run as that.
            Agent fair = watchFair ? overdue(Fairness.DEFAULT, enabled) : null;
            if (overdue != null) {
                chosen = overdue; // Fairness, not a choice: it follows from the run so far.
                if (keptPatience > 0 && overdue != enabled.get(0)) {
                    Schedule.Departure d = new Schedule.Departure(at(), overdue.id, once(overdue.name + " is overdue"));
                    if (fairly == null) {
                        departures.add(d);
                    } else {
                        fairly.add(new Fair(departures.size(), d));
                    }
                }
            } else {
                List<Choice.View> views = Views.of(scratch = enabled.toArray(scratch), n, self);
                Choice.Key key = at();
                choices++;
                int i;
                try {
                    List<Choice.View> blocked = config.oracle() instanceof Unwatching ? List.of() : notEnabled(self);
                    i = config.oracle().next(new Choice.Next(key, views, blocked));
                } catch (RuntimeException | Error e) {
                    if (signal(e)) {
                        throw e; // The oracle's own signals: the search's pruning, a replay that no longer fits.
                    }
                    throw fail(e); // Anything else is a bug in the caller's oracle, not the program's doing.
                }
                chosen = enabled.get(i);
                shown = views.get(i);
                departed = i != 0;
                if (i != 0) {
                    Choice.View usual = views.get(0);
                    departures.add(
                            new Schedule.Departure(key, chosen.id, once(views.get(i) + " goes before " + usual)));
                }
                if (fair != null
                        && (fair != chosen || departed)) { // Nor does fairness's taking someone name a departure.
                    unfair = true;
                    watchFair = false;
                }
            }
        }
        for (int i = 0; i < enabled.size(); i++) {
            Agent a = enabled.get(i);
            a.waited = a == chosen ? 0 : a.waited + 1;
        }
        return chosen;
    }

    /** As {@link #overdue}, but for the threads the oracle keeps waiting, which have more patience ({@link Steering#keeps}). */
    private Agent overdueUnlessKept(List<Agent> enabled) {
        int patience = config.fairness().patience(Rank.THREAD);
        for (int i = 0, n = enabled.size(); i < n; i++) {
            Agent a = enabled.get(i);
            if (a.rank != Rank.THREAD || a.waited < patience) {
                continue;
            }
            boolean keeps = steering.keeps(a.name);
            if (keeps && a.waited < keptPatience) {
                a.kept = true;
                keptLonger();
            } else if (!keeps && a.kept) {
                a.kept = false;
                a.waited = 0; // Let go now: overdue from here, not at once.
            }
        }
        Agent overdue = null;
        for (int i = 0, n = enabled.size(); i < n; i++) {
            Agent a = enabled.get(i);
            int p = a.kept ? keptPatience : config.fairness().patience(a.rank);
            if (a.waited >= p && (overdue == null || a.waited > overdue.waited)) {
                overdue = a;
            }
        }
        if (overdue != null) {
            overdue.kept = false;
        }
        return overdue;
    }

    /** From here the run isn't one made with fairness: its schedule is of one made without, with all that departs from that. */
    private void keptLonger() {
        if (fairly == null) {
            return;
        }
        synchronized (departures) {
            List<Schedule.Departure> all = new ArrayList<>();
            int made = 0;
            for (Fair f : fairly) {
                while (made < f.after) {
                    all.add(departures.get(made++));
                }
                all.add(f.departure);
            }
            all.addAll(departures.subList(made, departures.size()));
            departures.clear();
            departures.addAll(all);
        }
        fairly = null;
        unfair = true;
    }

    /** Who of {@code enabled} has been passed over for longer than {@code fairness} lets it be, the longest; or null. */
    private static Agent overdue(Fairness fairness, List<Agent> enabled) {
        Agent overdue = null;
        for (int i = 0, n = enabled.size(); i < n; i++) {
            Agent a = enabled.get(i);
            if (a.waited >= fairness.patience(a.rank) && (overdue == null || a.waited > overdue.waited)) {
                overdue = a;
            }
        }
        return overdue;
    }

    /** What the departures so far say happened, each once: a loop departs in the same few ways millions of times. */
    private final java.util.HashMap<String, String> descriptions = new java.util.HashMap<>();

    /** {@code description}, or the equal one an earlier departure has. */
    private String once(String description) {
        String had = descriptions.putIfAbsent(description, description);
        return had == null ? description : had;
    }

    /** The choice of who goes next that the run is at, or comes to next: after the last step of whoever stepped last. */
    private Choice.Key at() {
        return new Choice.Key(last == null ? "-" : last.id, last == null ? 0 : last.steps, -1);
    }

    /** How {@code agent}'s step turns out ({@link Ctx#choose}): the oracle's choice of {@code options}. */
    int resolve(Agent agent, String what, List<String> options, double departProbability, List<Double> weights) {
        if (options.size() < 2) {
            return 0;
        }
        Choice.Key key = new Choice.Key(agent.id, agent.steps, agent.resolves++);
        choices++;
        int i;
        try {
            i = config.oracle().resolve(new Choice.Resolve(key, agent.name, what, options, departProbability, weights));
        } catch (Prune p) {
            finish(Outcome.Kind.PRUNED, null);
            return 0;
        } catch (Diverged d) {
            finish(Outcome.Kind.DIVERGED, d.getMessage());
            return 0;
        } catch (RuntimeException | Error e) {
            if (signal(e)) {
                throw e;
            }
            throw fail(e);
        }
        if (i != 0) {
            departures.add(new Schedule.Departure(
                    key,
                    i,
                    once(agent.name + ": " + what + ": " + options.get(i) + " (usually: " + options.get(0) + ")")));
        }
        return i;
    }

    private Choice.View view(Agent a, ProgramThread self) {
        String instead = a instanceof ProgramThread t && t.instead != null && t.instead.enabled() ? t.instead.id : null;
        return new AgentView(a.id, a.name, a.rank, a.pending(), a == self, instead, a.frames);
    }

    /** The threads blocked as {@code self} sees them, when a listener asks: one supplier a thread, not one a step. */
    private java.util.function.Supplier<List<Choice.View>> blockedOf(ProgramThread self) {
        if (self == null) {
            return () -> blocked(null);
        }
        if (self.blockedViews == null) {
            self.blockedViews = () -> blocked(self);
        }
        return self.blockedViews;
    }

    /**
     * An agent, for views to keep: who it is, and a thread's stack, when asked for; empty for an agent with no code. A search
     * keeps views of a run's agents long after the run, and through its thread each would keep all the run had made: the
     * thread is let go of as the run ends.
     */
    static final class Stack implements java.util.function.Supplier<StackTraceElement[]> {
        final String id;
        final String name;
        final Rank rank;
        private volatile ProgramThread of;

        private Stack(Agent of) {
            this.id = of.id;
            this.name = of.name;
            this.rank = of.rank;
            this.of = of instanceof ProgramThread t ? t : null;
        }

        @Override
        public StackTraceElement[] get() {
            ProgramThread t = of;
            Thread carrier = t == null ? null : t.carrier;
            // Whole: the engine's own frames on top, for the layer above to trim.
            return carrier == null ? new StackTraceElement[0] : carrier.getStackTrace();
        }
    }

    /** For {@link Views#of}, which copies it: grown to the most agents a list has had. */
    private Agent[] scratch = new Agent[8];

    /**
     * {@link #blocked} at a choice, by what {@link AgentOrder#enabled} has just found: nothing has happened since, and a
     * guard is the machine's code, not to be asked twice a step for each thread that waits.
     */
    private List<Choice.View> notEnabled(ProgramThread self) {
        int n = 0;
        for (ProgramThread t : unfinished) {
            if (!t.done && !t.wasEnabled) {
                if (n == scratch.length) {
                    scratch = java.util.Arrays.copyOf(scratch, 2 * n);
                }
                scratch[n++] = t;
            }
        }
        return Views.of(scratch, n, self);
    }

    /** The threads that can't step now. */
    private List<Choice.View> blocked(ProgramThread self) {
        List<Choice.View> blocked = null;
        for (ProgramThread t : unfinished) {
            if (!t.done && !t.enabled()) {
                if (blocked == null) {
                    blocked = new ArrayList<>();
                }
                blocked.add(view(t, self));
            }
        }
        return blocked == null ? List.of() : blocked;
    }

    /** Adds a step to {@link #trace}: who takes it, what it does and where in the code, none of which is an identity. */
    private void traced(Agent chosen) {
        Op op = chosen.pending();
        long h = trace * 1_000_003 + chosen.id.hashCode();
        if (op != null) {
            h = h * 1_000_003 + op.what().hashCode();
            h = h * 1_000_003 + (op.site() == null ? 0 : op.site().hashCode());
        }
        trace = h;
    }

    // ---- the end ----

    /**
     * What the run's own code threw, where that wasn't the program's: the oracle, a listener, a hold, a guard. The
     * caller's failure, given back to the caller by {@link #run} once the run has unwound, never an outcome of the
     * program's. The first to end the run wins.
     */
    private volatile Throwable failure;

    /**
     * Whether {@code e} goes on as it was rather than fail the caller: the oracle's {@link Prune} and
     * {@link Diverged}, {@link Abort}, the unwinding of a run that has ended, and a {@link VirtualMachineError}. That
     * is the JVM's, not a bug in the caller's code: a program deep in a recursion runs out of stack wherever its
     * next call is, the engine's dispatch included, and the error is the program's, as at any call.
     */
    static boolean signal(Throwable e) {
        return e instanceof Prune || e instanceof Diverged || e instanceof Abort || e instanceof VirtualMachineError;
    }

    /**
     * Ends the run as one that lost control does, and unwinds every thread, for {@code t}: the run's own code threw.
     */
    Abort fail(Throwable t) {
        synchronized (this) { // As end: the run's thread and the host may both fail it.
            if (failure == null) {
                failure = t;
            }
        }
        end(Outcome.Kind.LOST_CONTROL, "the run's own code threw: " + t);
        throw new Abort();
    }

    /** Ends the run. Every parked carrier is woken at once to unwind; never returns to a caller that is one. */
    void finish(Outcome.Kind kind, String detail) {
        finish(kind, detail, OptionalInt.empty());
    }

    /** {@link #finish(Outcome.Kind, String)}, with the status an {@code EXITED} run's program gave. */
    void finish(Outcome.Kind kind, String detail, OptionalInt exitStatus) {
        if (outcome == null && kind != Outcome.Kind.PRUNED && kind != Outcome.Kind.DIVERGED && spi.discards()) {
            kind = Outcome.Kind.PRUNED;
            detail = null;
            exitStatus = OptionalInt.empty();
        }
        end(kind, detail, exitStatus);
        throw new Abort();
    }

    /**
     * Records the outcome, unless the run has one already (the first to end it wins), and wakes every parked
     * carrier to unwind. Returns: a thread that isn't one of the run's (the host) ends it so. Synchronized: the run's
     * own thread and the host may end it at the same moment.
     */
    void end(Outcome.Kind kind, String detail) {
        end(kind, detail, OptionalInt.empty());
    }

    private synchronized void end(Outcome.Kind kind, String detail, OptionalInt exitStatus) {
        if (outcome == null) {
            boolean stalled = (kind == Outcome.Kind.STEP_LIMIT || kind == Outcome.Kind.TIME_LIMIT) && stall != null;
            if (kind == Outcome.Kind.DEADLOCK || kind == Outcome.Kind.STEP_LIMIT || kind == Outcome.Kind.TIME_LIMIT) {
                output.addAll(spi.outputPending());
            }
            outcome = MAKING.outcome(
                    kind,
                    detail,
                    List.copyOf(output),
                    new Schedule(
                            departures,
                            List.of(),
                            config.options(),
                            config.edition(),
                            VERSION,
                            holds == null ? List.of() : holds.record(),
                            unfair),
                    steps,
                    choices,
                    now,
                    trace,
                    kind == Outcome.Kind.THREW ? thrown : null,
                    spi.uncaught(),
                    stalled ? stall.text() : null,
                    stalled ? stall.rules() : List.of(),
                    List.of(),
                    exitStatus);
        }
        aborted = true;
        for (ProgramThread t : new ArrayList<>(threads)) {
            // Not one that has left the run: idle, or carrying another run's thread, it would wake for nothing.
            Thread c = t.carrier;
            if (c != null && c != Thread.currentThread() && (t.ended == null || t.ended.getCount() != 0)) {
                LockSupport.unpark(c);
            }
        }
        ended.countDown();
        if (carriers.now.get() == 0) {
            over.countDown();
        }
    }
}

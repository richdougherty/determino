package nz.rd.determino.internal.engine;

import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * What a thread's code asks of the engine. Everything else (locks, memory, sleeping) is built on these. For
 * determino's own modules, as {@link Op} and {@link Engine.Spi} are: they may change in any release.
 */
public interface Ctx {
    /**
     * Where this thread is in the run's spawn tree, the same in every run: {@code t} for the first thread, then its
     * children {@code t.0}, {@code t.1}, ..., theirs {@code t.0.0}, and so on.
     */
    String id();

    /** The name it was spawned with, or its id if it had none. */
    String name();

    /** A scheduling point: says what this thread does next, and returns when it is this thread's turn to do it. */
    void step(Op op);

    /**
     * Takes {@code agent}'s next step in its place, as a step of this thread: a processor draining its own store
     * buffer at a fence. If the agent has nothing left to do by the time this thread's turn comes, a local step. A
     * search treats it as the agent's step taken: it is the step a departure may have passed over.
     */
    void stepFor(Engine.Internal agent);

    /**
     * As {@link #step}, for a step that says "I can't get further until someone else does something" without
     * blocking (a spin hint, a yield). Having taken it, this thread <em>stands aside</em>: it can't take its next
     * step until a step is taken that changes something it has used since its last pause, or until the spinners
     * have their turn, which in the usual order is when nothing else can happen. The step uses everything the
     * thread looked at, so {@code op} need only name it. Nothing here is a memory in the usual order: a thread
     * standing aside is a thread waiting, and the turn is an agent like the clock.
     */
    void pause(Op op);

    /**
     * The back-edge of a loop at {@code site} (a name that means the same in every run). A loop that looks at the
     * same shared things twice running and changes nothing is spinning for one of them, hint or no hint: its
     * back-edge is then a {@link #pause}. Otherwise no step is taken, except now and then in a loop of local work.
     */
    void loop(Object site);

    /**
     * As {@link #loop}, for a loop a rule says is a spin: what it changes itself, and what loops inside it carry
     * round, don't count. Two turns in a row that look at the same shared things make its back-edge a pause.
     */
    void spin(Object site);

    /**
     * The back-edge of a loop that has a state of its own which moves on (it stores to a local, or calls code
     * nobody sees inside): working, not waiting, whatever it reads. No step is taken, except now and then, so that
     * a long loop can be preempted where runs are fair and one that never ends reaches the step limit. The turn of
     * each loop it is inside is work too.
     */
    void work(Object site);

    /**
     * A value the loop whose back-edge comes next ({@link #carried}) carries from one turn to the next: a local it
     * reads before writing. A primitive as its bits; {@link #carry(Object)} for a reference.
     */
    void carry(long bits);

    /** As {@link #carry(long)}, for a reference: compared by identity. */
    void carry(Object value);

    /**
     * The back-edge of a loop at {@code site} whose only state of its own is the values just given to {@link #carry}.
     * While they change, it is working ({@link #work}). If they are what they were at its last back-edge, with no other
     * working loop's back-edge between, it has come round to where it was: as for {@link #loop}, it is spinning if it
     * also looked at the same things and changed nothing. With {@code site} null, forgets the values (a back-edge the
     * machine doesn't count).
     */
    void carried(Object site);

    /**
     * The steps from here to {@link #counted} only step a count by a constant ({@code turns++} on a field, an atomic's
     * {@code incrementAndGet} whose result is dropped, {@code counts[i] += 2}).
     */
    void counting();

    /**
     * The end of the steps {@link #counting} began. For the loop at {@code site} (if the thread is in it) and the loops
     * inside it, the changes they made are no change: a count the loop keeps for its own sake doesn't get it anywhere.
     * With {@code site} null (a count in no loop of its method), for every loop the thread is in. Only while no other
     * thread has touched the location since the loop began, and this thread hasn't read it except to count: once one has, the count is a change again, so an outcome that depends on it is never lost. A loop
     * outside {@code site}'s still sees the change (it may read the count when the inner loop ends).
     */
    void counted(Object site);

    /**
     * The step just taken declared a change it turned out not to make (a compare-and-set that failed, a lock that
     * was not free): for {@link #loop} it only looked.
     */
    void unchanged();

    /**
     * The step just taken only ordered this thread's other steps, though it says it touches anything (a fence): for
     * {@link #loop} it neither changed nor looked at anything, and it let nobody go on who stands aside.
     */
    void onlyOrdered();

    /**
     * The step just taken took a lock that nobody can look at without taking it (a monitor). For {@link #loop} it didn't
     * look at anything: what a loop waits for is what it finds under the lock, not the lock, which it always gets. Gives
     * what {@link #letLockGo} is to be passed.
     */
    long tookLock();

    /**
     * The step just taken let go of the lock whose taking gave {@code took}. Nor did it look at anything; and if the thread
     * has changed nothing in between, then for {@link #loop} taking the lock and letting it go changed nothing either: a
     * loop that looks at a flag under a lock is waiting for the flag.
     */
    void letLockGo(long took);

    /**
     * As {@link #step}, but the thread can only take the step once {@code guard} holds or the clock reaches
     * {@code deadline} ({@link Engine#NEVER} for none). False if it was the deadline.
     */
    boolean await(Op op, BooleanSupplier guard, long deadline);

    /**
     * As {@link #await(Op, BooleanSupplier, long)}, for a wait whose op depends on what its guard looks at (a
     * condition over fields read as it is evaluated): {@code op} is asked after each evaluation of {@code guard},
     * and must then use everything that evaluation read.
     */
    boolean await(java.util.function.Supplier<Op> op, BooleanSupplier guard, long deadline);

    /** How the step being taken turns out: option 0 is the usual. */
    int choose(String what, List<String> options, double departProbability);

    /**
     * As {@link #choose(String, List, double)}, with a random oracle taking each option as often as its weight says
     * (relative weights; option 0 is still the usual, the one every other oracle starts from).
     */
    int chooseWeighted(String what, List<String> options, List<Double> weights);

    /** A new thread, runnable at once. */
    Ctx spawn(String name, Body body);

    /** As {@link #spawn(String, Body)}; a daemon thread doesn't keep the run going. */
    Ctx spawn(String name, Body body, boolean daemon);

    /** Said of a thread before it first runs: it has a stack of {@code bytes} at the least, or the usual one if larger. */
    void asksForStack(long bytes);

    /**
     * Counts one round of a loop that takes no step, and returns how many this thread has gone round since the run's
     * last choice, this one included: 1 after any choice. Code that can't step inside a loop counts it here, to see
     * a spin that waits for a thread that can't run.
     */
    long unsteppedRound();

    /** Whether another thread of the run has ended. */
    boolean ended(Ctx other);

    /** The step another thread is blocked waiting to take, or null if it can take its next step (or has ended). */
    Op blockedOn(Ctx other);

    /**
     * Where another thread's code is, as its carrier's stack (innermost first, the engine's own frames included, for
     * the layer above to trim); empty if it hasn't run or has ended. For this thread itself, ask the JVM.
     */
    StackTraceElement[] stackOf(Ctx other);

    /** Whether another thread's wait has a deadline. */
    boolean timed(Ctx other);

    /** The run's virtual time, in nanoseconds from its start. */
    long now();

    /** The time {@code millis} from now; {@link Engine#NEVER} if that is past the end of time. */
    default long afterMillis(long millis) {
        return millis > (Engine.NEVER - now()) / 1_000_000 ? Engine.NEVER : now() + millis * 1_000_000;
    }

    /** The time {@code nanos} from now; {@link Engine#NEVER} if that is past the end of time. */
    default long afterNanos(long nanos) {
        return nanos > Engine.NEVER - now() ? Engine.NEVER : now() + nanos;
    }

    /** The id the next thread this one spawns will have. */
    String nextChild();

    /** Adds to the run's output (what searches group outcomes by). */
    void emit(String text);

    /** The engine running this thread, as the layer above it sees it ({@link Engine.Spi}). */
    Engine.Spi engine();
}

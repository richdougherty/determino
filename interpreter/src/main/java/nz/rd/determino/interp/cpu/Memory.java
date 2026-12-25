package nz.rd.determino.interp.cpu;

import java.util.List;
import java.util.function.UnaryOperator;
import nz.rd.determino.interp.Platform;
import nz.rd.determino.interp.sched.Chooser;

/**
 * A processor's memory as instructions meet it, in steps. The layer above (the JIT's access code) says which
 * instruction; this layer says what it may read and when a store is seen by others.
 *
 * <p>A value carries a <em>dependency</em>: a number that only this layer gives meaning to (for AArch64, how far into
 * memory the value's sources reach). The interpreter keeps it with the value and gives it back as the address or data
 * dependency of a later access. Models that need none use 0.
 */
public interface Memory {
    /** RACY: as PLAIN, and not even after an earlier RACY load of the same place by its thread (no processor here does that; the language allows it). */
    enum LoadKind { PLAIN, WEAK_ACQUIRE, ACQUIRE, RACY }

    enum StoreKind { PLAIN, RELEASE }

    /**
     * Barriers with no access: all, loads before against everything after, stores before against stores after; and
     * POWER's two others: {@code lwsync}, every pair but a store then a load, and {@code isync}, which puts later loads
     * after the branches before it. A memory refuses a kind that is not its processor's.
     */
    enum Barrier { FULL, LOAD, STORE, LWSYNC, ISYNC }

    /** What an atomic instruction's function returns to write nothing. */
    Object NO_WRITE = new Object();

    Object load(int thread, Loc loc, long addressDep, LoadKind kind);

    /**
     * The next load's value may be returned unfinished (a {@link Late}): the caller only moves it until something
     * needs it. Without this every load returns the value itself.
     */
    default void nextLoadMayStayLate() {}

    /**
     * For random runs: an access that could finish when reached is left unfinished only one time in {@code oneIn}, by
     * a choice. (A real processor finishes nearly every access at once; a search needs no such choice, as the
     * scheduler may finish an access as its very next step.)
     */
    default void mostlyFinishWhenReached(int oneIn) {}

    /** The dependency of the value that the last {@link #load} or {@link #atomic} of this thread returned. */
    long lastDep();

    void store(int thread, Loc loc, Object value, long addressDep, long dataDep, StoreKind kind);

    /**
     * One atomic instruction (a locked instruction; CASAL, SWPAL, LDADDAL): reads the place, and writes what
     * {@code update} gives for the value read unless that is {@link #NO_WRITE}. Returns the value read.
     */
    Object atomic(int thread, Loc loc, long addressDep, long dataDep, UnaryOperator<Object> update, LoadKind load, StoreKind store);

    void barrier(int thread, Barrier b);

    /** A branch was taken on a value with this dependency. */
    default void branch(int thread, long dep) {}

    /**
     * The thread makes known all it has seen and stored so far, for a hand-over that is not an access of the program's:
     * starting a thread, finishing a class's initialization. Returns a stamp for {@link #observes}.
     */
    default long published(int thread) {
        return 0;
    }

    /** The thread has seen everything that was {@link #published} with this stamp. */
    default void observes(int thread, long stamp) {}

    /** Two dependencies as one: what a value computed from both rests on. */
    default long join(long a, long b) {
        return Math.max(a, b);
    }

    /** Everything the thread has reached has finished before it goes on: for what the runtime does outside the program's code. */
    default void settle(int thread) {}

    /** Places that only one thread can be reaching: the memory need not offer steps of its own for them. */
    default void unshared(java.util.function.Predicate<Loc> unshared) {}

    /** Whether a plain or volatile access of the program's only enters the memory when reached, and finishes as a step of the memory's. */
    /** Whether a load may hand the program a value that is not yet known (cpu.Late). */
    default boolean valuesMayBeLate() {
        return false;
    }

    default boolean finishesLater() {
        return false;
    }

    /** Whether {@link #state} and {@link #depState} are this memory's whole state: else a search cannot go by states seen. */
    default boolean hasState() {
        return false;
    }

    /** The memory's state: what its threads have not finished, what has not reached memory. */
    default void state(nz.rd.determino.interp.Digest d) {
        throw new UnsupportedOperationException(name());
    }

    /** What a dependency stands for, in a form that is the same however the run came to it. */
    default void depState(long dep, nz.rd.determino.interp.Digest d) {
        d.add(dep);
    }

    /** Whether a step of the memory's own must be taken to depend on every step of its thread, whatever the two touch. */
    default boolean ownStepsDependOnThread() {
        return true;
    }

    /** Whether a thread that reads a write is thereby after everything the writing thread did before it. */
    default boolean readsOrder() {
        return !promises();
    }

    /** What the memory holds of the heap outside the heap: values of accesses not finished. For the collector. */
    default void held(java.util.function.Consumer<Object> into) {}

    /** A second thread exists from here on: until then every model is one thread's plain memory. */
    void concurrent();

    /** A store that has not reached memory: whose, and to where. */
    /**
     * A step of the memory's own. {@code dependsOnThread}: it must be taken to depend on every step of its thread;
     * {@code also}: other places it may write.
     */
    record Pending(int thread, Loc loc, boolean write, long number, boolean dependsOnThread, List<Loc> also) {
        Pending(int thread, Loc loc) {
            this(thread, loc, true, 0, false, List.of());
        }

        Pending(int thread, Loc loc, boolean write, long number) {
            this(thread, loc, write, number, false, List.of());
        }
    }

    /** Whether a read's step changes what other threads' steps at its place can do, as a write's does. */
    default boolean readsOrderWrites() {
        return false;
    }

    /** The thread has ended. */
    default void ended(int thread) {}

    /** Steps of the memory's own that may happen now: for each thread with pending stores, the next to reach memory. */
    default List<Pending> pending() {
        return List.of();
    }

    /** Where the thread's stores that have not reached memory go; a step of the thread's that writes may send them all. */
    default List<Loc> buffered(int thread) {
        return List.of();
    }

    /** Whether the memory puts all stores in one order, so that two stores to different places don't commute. */
    default boolean storesOrdered() {
        return false;
    }

    /** Of the last step of the memory's own: the value it stored or loaded, for whoever tells of the run; null if this memory doesn't say. */
    default Object lastFinished() {
        return null;
    }

    default void runPending(int i) {
        throw new IllegalStateException();
    }

    /** Whether this thread has stores that have not reached memory. */
    default boolean hasPending(int thread) {
        return false;
    }

    // ---- promises: a store made known before its thread reaches it ----

    /** Whether a thread may promise stores in this memory. */
    default boolean promises() {
        return false;
    }

    /** The thread promises this store: others may read it from now on, and the thread must come to make it. */
    default void promise(int thread, Loc loc, Object value) {
        throw new IllegalStateException();
    }

    /** Whether the thread has promised stores that it has not yet made. A run that ends so is no run of the model. */
    default boolean owes(int thread) {
        return false;
    }

    /** Whether the thread has promised a store to this place that it has not yet made. */
    default boolean owes(int thread, Loc loc) {
        return false;
    }

    /** Who is told of each store that is a new write of its thread's: what a search may offer as promises in later runs. */
    interface Stores {
        void stored(int thread, Loc loc, Object value);
    }

    default void tell(Stores stores) {}

    String name();

    static Memory of(Platform.Arch arch, Chooser chooser) {
        // -Dinterp.memory=views: the earlier models (a store buffer; views and promises), kept to check the Core against.
        boolean views = "views".equals(System.getProperty("interp.memory"));
        return switch (arch) {
            case SEQUENTIAL -> new Sequential();
            case WEAKEST -> new Core(Core.WEAKEST, chooser);
            case X86_64, X86_32 -> views ? new X86Tso() : new Core(Core.X86, chooser);
            case AARCH64, ARM32 -> !views ? new Core(Core.AARCH64, chooser) : new Arm64Views(chooser, !"false".equals(System.getProperty("interp.promises")));
            case PPC64 -> views ? new PowerViews(chooser) : new Core("storage".equals(System.getProperty("interp.power")) ? Core.POWER_STORAGE : Core.POWER, chooser);
        };
    }
}

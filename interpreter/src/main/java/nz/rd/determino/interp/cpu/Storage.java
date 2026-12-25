package nz.rd.determino.interp.cpu;

import java.util.List;
import java.util.function.UnaryOperator;

/**
 * What a {@link Core}'s windows finish against: where a finished store is, and what a finishing load reads. The window
 * says when an access finishes; the storage says what that means for the other threads. Places that only one thread
 * can be reaching never come here.
 */
public interface Storage {
    /** A store of the thread's has finished. */
    void write(int thread, Loc loc, Object value);

    /**
     * The thread is about to read the place, by a step the scheduler took for it: what may newly reach it there does,
     * or doesn't. One memory has nothing to do here.
     */
    void arrives(int thread, Loc loc);

    /** What a load of the thread's reads now. */
    Object read(int thread, Loc loc);

    /** An atomic instruction, everything before it in its thread finished: reads, and writes unless {@link Memory#NO_WRITE}. */
    Object atomic(int thread, Loc loc, UnaryOperator<Object> update);

    /** A barrier of the thread's is reached by all before it. Returns what to ask {@link #passed} with. */
    Object barrier(int thread, Memory.Barrier kind);

    /** Whether what follows the barrier in its thread may go on. */
    boolean passed(Object barrier);

    /** The barrier is passed now, whatever that takes. */
    void pass(Object barrier);

    /** {@code thread} has seen all that {@code of} has seen and written: a thread started, joined, a class initialized. */
    void observes(int thread, int of);

    /** The thread has ended: nothing need reach it any more. */
    void ended(int thread);

    /** Whether a load's step changes what other threads' steps at its place can do, as a store's does. */
    boolean readsOrderWrites();

    /** The other places that a step of the thread's at {@code loc} (null: any step that finishes all) may bring something to or from. */
    List<Loc> behind(int thread, Loc loc);

    /** Everything of the storage that can change what the program does from here, for telling one state of the machine from another. */
    default void state(nz.rd.determino.interp.Digest d) {}
}

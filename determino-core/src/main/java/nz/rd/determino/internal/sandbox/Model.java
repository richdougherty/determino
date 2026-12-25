package nz.rd.determino.internal.sandbox;

import java.util.LinkedHashMap;
import java.util.Map;
import nz.rd.determino.internal.engine.Ctx;

/**
 * A memory model that decides what each read returns (the JMM, ARM): {@link Machine} keeps real memory holding the
 * latest write, tells the model about every access and synchronisation, and returns what the model says a read
 * sees. SEQUENTIAL has none; X86_64 has its store buffers instead ({@link Tso}), which delay the write to memory
 * itself.
 */
interface Model {
    /** The model that decides what reads see on {@code machine}, or null under SEQUENTIAL and X86_64. */
    static Model of(Machine machine) {
        MachineConfig.MemoryConfig memory = machine.config.memory();
        Sites sites = machine.program.sites;
        java.util.function.Predicate<String> loaded = machine.loadedClasses::contains;
        boolean loadBuffering = memory.on(ScopedAnomaly.LOAD_BUFFERING);
        return switch (memory.model()) {
            case JMM -> new Jmm(
                    memory.dependencyOrdering(),
                    !memory.incoherentPlainReads(),
                    memory.on(ScopedAnomaly.HOISTING),
                    machine.compiler::hoistingAt,
                    sites,
                    loaded,
                    loadBuffering,
                    memory.historyDepth(),
                    memory.scopes());
            case ARM64 -> new Arm(
                    Mapping.hotSpot(memory.model()),
                    sites,
                    loaded,
                    loadBuffering,
                    memory.on(ScopedAnomaly.LOAD_SCHEDULING),
                    machine.compiler::loadSchedulingAt,
                    memory.historyDepth());
            case ARM32, POWER -> new NonMca(
                    Mapping.hotSpot(memory.model()), sites, loaded, loadBuffering, memory.historyDepth());
            case SEQUENTIAL, X86_64 -> null;
        };
    }

    enum Fence {
        FULL,
        ACQUIRE,
        RELEASE,
        LOAD_LOAD,
        STORE_STORE;

        /** A fence by its {@code VarHandle} or {@code Unsafe} method name ({@code fullFence}, {@code loadLoadFence}...). */
        static Fence named(String method) {
            return switch (method) {
                case "fullFence" -> FULL;
                case "acquireFence", "loadFence" -> ACQUIRE;
                case "releaseFence", "storeFence" -> RELEASE;
                case "loadLoadFence" -> LOAD_LOAD;
                case "storeStoreFence" -> STORE_STORE;
                default -> throw new IllegalArgumentException(method);
            };
        }
    }

    /**
     * What {@code ctx} reads: {@code actual} is what memory holds.
     *
     * @param site this load's own site, and {@code sources} the load sites that produced {@code o} (null: unknown)
     * @param finalOf the declaring class, for a read of a final field; else null
     */
    Object read(
            Ctx ctx,
            Object o,
            String field,
            Object actual,
            Jmm.Mode mode,
            int site,
            int[] sources,
            boolean initialising,
            String describe,
            String finalOf);

    /**
     * Code nobody sees inside ({@code Object.clone}, {@code Arrays.copyOf}) reads fields or elements of {@code o} from
     * memory as it is: the latest writes made. The thread's later reads of them go no further back, and since nothing
     * tells which reads go through a reference it was given so (a copy's field), all of them come after what published
     * that reference. More than hardware orders, never less.
     *
     * @param fields the fields' or elements' keys, or null for all of the object's
     */
    void readUnseen(Ctx ctx, Object o, String[] fields);

    /**
     * The load at {@code site} is about to read several elements of {@code array} as one location: those at the keys {@code
     * elements}, which hold {@code values}. If its index was promised, it can't have missed what the write that keeps the
     * promise comes after.
     */
    default void spanning(Ctx ctx, Object array, String[] elements, Object[] values, int site) {}

    /**
     * The JVM has read a field as the program asked it to, through a {@code MethodHandle} or reflection, and it returned what
     * memory held: a plain read, as {@code VarHandle.get} is, so where the hardware keeps one location's reads in order, no later
     * read of the field is older. Nothing to tell where a plain read holds no other back.
     */
    default void readByTheJvm(Ctx ctx, Object o, String field) {}

    /**
     * Code nobody sees inside is about to write elements of {@code array}, as part of {@code ctx}'s step ({@code Arrays.fill},
     * {@code sort}, a buffer's {@code put}). The model finds a value it didn't write at its next look, and takes it for a
     * write that every thread sees; what that one has to bring along, as the thread's own plain store would, is noted now.
     *
     * @param elements the elements' names and values, as memory holds them before
     */
    void writesUnseen(Ctx ctx, Object array, Map<String, Object> elements);

    /** Those of an object's locations that {@code fields} names (null: all), as {@code known} has them: the others have never been stored to. */
    static <T> Map<String, T> named(Map<String, T> known, String[] fields) {
        if (known == null || fields == null) {
            return known == null ? Map.of() : known;
        }
        Map<String, T> named = new LinkedHashMap<>();
        for (String field : fields) {
            T location = known.get(field);
            if (location != null) {
                named.put(field, location);
            }
        }
        return named;
    }

    /**
     * A call into instrumented code is about to be made, its arguments produced by {@code call}'s load sites; the
     * callee's {@link #parameter} hooks follow if it is instrumented. For dependency ordering across calls.
     */
    default void handOver(Ctx ctx, Sites.HandOver call) {}

    /** The method just entered holds {@code value} in a reference parameter that reads go through. */
    default void parameter(Ctx ctx, Object value, Sites.Parameter parameter) {}

    /**
     * A write, already in memory. Returns what memory is to hold now: the location's last write in coherence order,
     * which is {@code value} unless the model placed this one before later writes (2+2W). The caller puts it back in
     * memory if it isn't {@code value}, so that what reads memory as it is (a read-modify-write, code outside the
     * model) sees what the model's latest write is.
     *
     * @param site the store's own site, whose {@link Sites#sources} are the loads its value came from; -1 if it has none
     */
    Object write(
            Ctx ctx, Object o, String field, Object old, Object value, Jmm.Mode mode, boolean initialising, int site);

    /**
     * Whether the barrier the model puts before a read ({@code store} false) or a write in {@code mode} is a step of
     * its own, which the caller takes first ({@link #barrierBefore}). A full barrier is: its place among the other
     * full barriers may come before the access's place in memory (ARMv7's {@code DMB; STR}: R and RWC).
     */
    default boolean splitsBarrierBefore(Jmm.Mode mode, boolean store) {
        return false;
    }

    /** That barrier, in a step of its own just taken; the access's {@link #read} or {@link #write} then leaves it out. */
    default void barrierBefore(Ctx ctx, Jmm.Mode mode, boolean store) {}

    /**
     * What every write changes besides its own location, if the model keeps all writes in one order (ARM's
     * timestamps): then two writes to different locations don't commute, and their steps have to say so. Null if
     * writes to different locations are unordered (the JMM).
     */
    default Object order() {
        return null;
    }

    /** What an access is, for {@link #barrierOrder}. */
    enum Accessing {
        LOAD,
        STORE,
        READ_MODIFY_WRITE,
        MONITOR
    }

    /**
     * What an access in {@code mode} changes besides its location, if the model takes a full barrier in its step and full
     * barriers are in one order (ARMv7's {@code LDR; DMB}): two such steps don't commute, whatever they touch. Null: nothing.
     */
    default Object barrierOrder(Accessing what, Jmm.Mode mode) {
        return null;
    }

    /**
     * Asked before the step of a plain read of a field, where the model can let a read return a value that hasn't
     * been written ({@link Promises}): whether this one is to, which is a choice. If so the {@link #read} that
     * follows returns it, and that step changes its location (other reads there may now return it too), so it
     * says so.
     */
    default boolean promises(Ctx ctx, Object o, String field, Jmm.Mode mode, String describe) {
        return false;
    }

    /**
     * Whether some read was given a value that no write then supplied (load buffering: {@link Promises}). A run that
     * ends so is not an execution of the program and is discarded.
     */
    default boolean promiseBroken() {
        return false;
    }

    /**
     * What the read-modify-write about to be made reads: {@code actual}, what memory holds, or (the JMM) an older write
     * that it comes right after. Memory is to hold that while it is made; {@link #readModifyWrite} follows in the same step.
     */
    default Object toUpdate(
            Ctx ctx, Object o, String field, Object actual, Jmm.Mode mode, boolean initialising, String describe) {
        return actual;
    }

    /** The one {@link #toUpdate} was asked about wasn't made: it threw. */
    default void notUpdated(Ctx ctx) {}

    /** The operation on real memory. */
    interface Update<E extends Throwable> {
        Object make() throws E;
    }

    /** Puts a value in the location, whatever is there. */
    interface Put<E extends Throwable> {
        void put(Object value) throws E;
    }

    /**
     * Makes {@code update} on what {@link #toUpdate} has it read, which is in memory for as long as it takes. If it
     * throws, memory holds {@code actual} again. The caller tells the model what it did ({@link #readModifyWrite}).
     */
    default <E extends Throwable> Object updating(
            Ctx ctx,
            Object o,
            String field,
            Object actual,
            Jmm.Mode mode,
            boolean initialising,
            String describe,
            Put<E> location,
            Update<E> update)
            throws E {
        Object reads = toUpdate(ctx, o, field, actual, mode, initialising, describe);
        if (reads == actual) {
            return update.make();
        }
        location.put(reads);
        try {
            return update.make();
        } catch (Throwable t) {
            location.put(actual);
            notUpdated(ctx);
            throw t;
        }
    }

    /**
     * A compare-and-set, exchange or get-and-update: reads the latest, and writes {@code after} if it
     * {@code wrote}: a compare-and-set that failed didn't, a get-and-set of the value already there did.
     * Atomic in every mode; {@code mode} says only what it orders: its read acquires if it is {@code ACQUIRE} or
     * {@code VOLATILE}, its write releases if it is {@code RELEASE} or {@code VOLATILE} ({@code PLAIN}: neither).
     *
     * @param before what memory held before it, and before what {@link #toUpdate} had put there
     * @return what memory is to hold now: {@code after}, unless it came before a write already made
     */
    Object readModifyWrite(
            Ctx ctx,
            Object o,
            String field,
            Object before,
            Object after,
            boolean wrote,
            Jmm.Mode mode,
            int site,
            boolean initialising,
            String describe);

    /** Leaving a monitor, or anything else that publishes through {@code sync}. */
    void release(Ctx ctx, Object sync);

    void acquire(Ctx ctx, Object sync);

    /**
     * Code that isn't stepped looked at {@code state} with a volatile load ({@code ConcurrentHashMap.get}), before its {@link
     * #acquire}: what this thread did that such a load waits for comes before whatever then changes the state ({@link
     * #changed}). So a thread that stores a volatile and doesn't find an entry, and one that puts the entry and loads the
     * volatile, don't both miss the other's.
     */
    default void looked(Ctx ctx, Object state) {}

    /** Code that isn't stepped is to change {@code state}, before the fence of its call: after all that {@link #looked}. */
    default void changed(Ctx ctx, Object state) {}

    /** A monitor was entered (not one the thread held already), after its {@link #acquire}: the barrier the CPU's code has there. */
    default void monitorEntered(Ctx ctx) {}

    /** A monitor was left (not a nested block's end), after its {@link #release}. */
    default void monitorLeft(Ctx ctx) {}

    /** {@code Thread.start}: everything the parent has done happens before the child. */
    void started(Ctx parent, Ctx child);

    /** A join that returned, or an {@code isAlive} that said no: the thread's end is seen. */
    void joined(Ctx joiner, Ctx ended);

    /** The end of a constructor of {@code declaringClass}. */
    void freeze(Ctx ctx, Object o, String declaringClass, boolean initialising);

    void fence(Ctx ctx, Fence fence);

    /** Whether {@code fence} changes what other threads' barriers do, so that it matters when it comes among their steps. */
    default boolean fenceReachesOthers(Fence fence) {
        return false; // Asked of a release and a store-store fence; the others are always taken to.
    }

    /**
     * The end of a constructor that wrote a volatile field (and whose class has no final fields, which {@link #freeze}
     * covers): HotSpot's PPC64 port puts its constructor barrier there too. Nothing elsewhere.
     */
    default void volatileConstructorEnd(Ctx ctx) {}

    /**
     * For the run's collector: every value a read of one of {@code o}'s locations (null: the statics) could still
     * return, old ones included. A stale read may yet show any of them, so each is as reachable as {@code o} is.
     */
    default void held(Object o, java.util.function.Consumer<Object> edge) {}

    /**
     * A collection that the run makes, by the host's collector, has stopped every thread: each has seen what was written so
     * far, and reads nothing older from now on. So what the model knows of any location goes, and memory as it is takes its
     * place: else an object that the program has dropped would live on in a value that a read might still have returned.
     *
     * <p>Outcomes given up: the Java memory model's letter would let a thread read an older value all the same (a run without
     * the collection shows it), and in a run of several JVMs ({@code Nodes}) all their threads count as stopped. A read
     * already hoisted out of its loop stays so. With promises open nothing goes, as they are kept by writes to come. The
     * run's own collector asks {@link #held} instead.
     */
    default void collected() {}

    /**
     * Whether {@code unpark} happens before the {@code park} it ends returns. The JMM doesn't promise it (a plain flag
     * and an unpark is a broken latch by its letter); real hardware gives it, the park and unpark paths being full of
     * barriers, and the JDK's own locks rely on it.
     */
    default boolean parkingSynchronises() {
        return false;
    }

    /**
     * A place a compiler can't keep a value in a register across: a call it can't see into (a yield, a spin hint, a
     * JDK call). Under a model that hoists reads, they are read again after it.
     */
    default void compilerBarrier(Ctx ctx) {}
}

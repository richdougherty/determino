package nz.rd.determino.internal.sandbox;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import nz.rd.determino.internal.engine.Ctx;

/**
 * ARMv8 as HotSpot compiles Java for AArch64: the view-based
 * machine of Pulte et al., "Promising-ARM/RISC-V" (PLDI 2019).
 *
 * <p>Memory is one set of messages (writes) ordered by timestamp across all locations, which makes it multi-copy
 * atomic. Each thread has views bounding what its next accesses may do. A read with pre-view {@code pre} may return
 * the last message to its location at or before {@code max(pre, coh)}, or any later one: the latest is the usual,
 * a staler one a departure. A write gets a timestamp above its pre-view and everything its thread has seen of its
 * location, but possibly below messages to other locations (a departure: stores to different locations become
 * visible out of order), and below other threads' messages to its own location that no read has gone past (a
 * departure too: coherence order isn't execution order, 2+2W). Acquire reads ({@code LDAR}) raise the views of what follows, release writes
 * ({@code STLR}) go above what precedes, {@code LDAR} after {@code STLR} is ordered; fences raise the views they
 * order.
 *
 * <p>HotSpot's mapping: plain and opaque accesses are {@code LDR}/{@code STR}; acquire and volatile loads
 * {@code LDAR}; release and volatile stores {@code STLR}; read-modify-writes read the latest message and write
 * right after it, acquiring and releasing as their mode does ({@code LDAXR}/{@code STLXR} for a volatile one; an
 * acquire one's store is an {@code STXR}, a release one's load an {@code LDXR}; a plain one orders nothing: whatever instruction
 * HotSpot picks, it puts no barrier around it that keeps the compiler from moving other accesses across); {@code fullFence} and {@code releaseFence} are {@code DMB ISH}, {@code acquireFence} and
 * {@code loadLoadFence} {@code DMB ISHLD}, {@code storeStoreFence} {@code DMB ISHST}. Monitors are an acquire and a
 * release; thread start and join are full barriers; a constructor's end is the {@code DMB ISHST} HotSpot puts there.
 *
 * <p>Approximations, each on the strong (sound) side: address dependencies come from
 * the shared {@link AddressDependencies} (a read through an object is ordered after the loads that gave the reference, and an element's after those that gave its index); a
 * write's data and control dependencies come from {@link WriteDependencies}: a field store is ordered after the field loads its
 * value was computed from and after every load whose value went anywhere else (a branch, a call, an index), which
 * is every earlier load unless the rewriter could see otherwise. A thread that reads its own store back is ordered after all of
 * those, where the hardware has only its data and address dependencies. A store's place is chosen among the few gaps
 * nearest the end.
 *
 * <p>Load buffering, if the scenario asks for it, is by promises as in the paper, with one difference: a promise is
 * made when it is read, not certified. A plain read of a field may return a constant that some store in a
 * class the run has loaded writes to it: that is a message at the end of memory, read under the usual view rules, so whatever
 * depends on it is ordered after it. (A value guessed by the reader alone won't do: other threads' views have to respect
 * its place in memory, or WRC with a data dependency gives what ARM forbids.) It is kept by a later plain store of that value to that location by a thread
 * for which everything the store is ordered after is still below the promise (its dependencies, its fences, what
 * it has seen of the location). A run that ends with a promise not kept is discarded.
 */
final class Arm implements Model {
    /** How many of the latest gaps in memory a store may be placed in, besides the end (2 is what the table needs, and each one multiplies a search). */
    private static final int WINDOW = 2;
    /** Timestamps kept for placing stores: only the latest matter. */
    private static final int STAMPS_KEPT = 64;
    /**
     * How many of a location's latest writes a read may go back over, or a write be placed before, as the run has it
     * ({@code Sandbox.historyDepth}).
     */
    private final int depth;

    private static final int GLOBAL = -1;
    /** The writer of a promise nobody has kept yet. */
    private static final int PROMISED = -2;

    /** @param at when it was written, in virtual nanoseconds (NEVER_SEEN_AS_OLD for the initial and unseen values) */
    private record Message(Object value, double ts, int thread, long at) {
        Message(Object value, double ts, int thread) {
            this(value, ts, thread, Long.MIN_VALUE);
        }
    }

    /**
     * A write this long ago (virtual time) has reached every core: real stores become visible within microseconds, so
     * a read made long after can't return what it overwrote. (In a run where no time passes, staleness is bounded by
     * {@link Jmm#EVENTUAL_VISIBILITY} reads instead.)
     */
    static final long VISIBLE_AFTER = 1_000_000;

    /** A location's messages, in timestamp order, and its read floor. */
    private static final class Messages {
        final List<Message> list = new ArrayList<>();
        /** Later writes here go above this: past reads chose the last message at or before their pre-view. */
        double floor;
        /** The last read-modify-write's message: nothing goes between it and the message it read. */
        double exclusive;
        /** The place of a value that the model finds here and didn't write ({@link Arm#writesUnseen}); null: after all others, for every thread. */
        Message unseen;
        /** Whose call wrote it. */
        ThreadState unseenBy;

        final Map<Integer, Integer> staleStreak = new HashMap<>();
        /** What real memory held after the last write here the model saw (the latest message may be a promise, or a write placed earlier). */
        Object real;

        int promises;

        /** The latest message that has been written: what a read that must see memory as it is returns. */
        Message written() {
            return list.get(writtenAt());
        }

        /** Where it is. Not {@code indexOf}, which may call the {@code equals} of the program's values. */
        int writtenAt() {
            int i = list.size() - 1;
            while (list.get(i).thread() == PROMISED) {
                i--;
            }
            return i;
        }
    }

    /**
     * A thread's own store at {@code ts} as the thread itself reads it, from the store buffer: ordered after what the store
     * waited for ({@code view}), and not after its place in memory. An {@code exclusive} one (a read-modify-write's) isn't
     * given to an acquiring load like that.
     */
    private record Forward(double ts, double view, boolean exclusive) {}

    private static final class ThreadState {
        final int index;
        /** The message its read-modify-write is to read, chosen in that step ({@link Arm#toUpdate}); null: the latest written. */
        Message update;

        final Map<Messages, Double> coh = new IdentityHashMap<>();
        /**
         * With the compiler layer: per location, what binds every plain read whatever reference it goes through (what
         * was seen before the last compiler barrier, and the thread's own writes): {@link #atBarrier}. Kept as its
         * difference from {@link #coh}, for the locations where a plain read has seen more since the barrier, so that
         * a barrier costs what changed since the last one, not every location the thread has seen.
         */
        Map<Messages, Double> barrierLag = new IdentityHashMap<>();

        /** Per receiver path (its load sites), what reads through that path have seen since the last barrier. */
        Map<Messages, Map<String, Double>> cohByPath = new IdentityHashMap<>();

        double atBarrier(Messages m) {
            Double lag = barrierLag.get(m);
            return lag != null ? lag : coh.getOrDefault(m, 0.0);
        }

        /** Sets {@code m}'s coherence to {@code c}; with {@code binds}, what binds every read rises to {@code ts}. */
        void cohere(Messages m, double c, double ts, boolean binds) {
            double at = atBarrier(m);
            coh.put(m, c);
            if (binds) {
                at = Math.max(at, ts);
            }
            if (at == c) {
                barrierLag.remove(m);
            } else {
                barrierLag.put(m, at);
            }
        }

        /** Its own latest store to each location, which it may read before any other thread can see it. */
        final Map<Messages, Forward> forwards = new IdentityHashMap<>();

        double vrOld;
        double vwOld;
        double vrNew;
        double vwNew;
        double vRel;
        /** What its writes are ordered after: their data and control dependencies. */
        final WriteDependencies<Double> deps;

        final AddressDependencies<Double> tracker;
        /** The value its next read is to be promised, chosen before that step; null for none. */
        Object[] promise;

        ThreadState(int index, Sites sites) {
            this.index = index;
            this.tracker = new AddressDependencies<>(sites, 0.0, Math::max);
            this.deps = new WriteDependencies<>(sites, 0.0, Math::max);
        }

        double all() {
            return Math.max(Math.max(vrOld, vwOld), Math.max(vrNew, vwNew));
        }

        void raiseAll(double v) {
            vrOld = Math.max(vrOld, v);
            vwOld = Math.max(vwOld, v);
            vrNew = Math.max(vrNew, v);
            vwNew = Math.max(vwNew, v);
        }
    }

    private final TreeSet<Double> stamps = new TreeSet<>();
    /** Everything at or below this is visible to every thread (static initialisers, writes the model didn't see). */
    private double global;

    private final Map<String, ThreadState> threads = new HashMap<>();
    private final WeakIdentityMap<Map<String, Messages>> locations = new WeakIdentityMap<>();
    private final Map<String, Messages> statics = new HashMap<>();
    private final WeakIdentityMap<Double> syncs = new WeakIdentityMap<>();

    private final Sites sites;
    /** Whether this run has loaded a class (by binary name): only the constants its stores write are promised. */
    private final java.util.function.Predicate<String> loaded;

    private final boolean loadBuffering;
    /** Promises read and not yet kept. */
    private int promised;
    /** How many reads were offered one ({@link Promises#chance}). */
    private int promisesOffered;
    /** A read-modify-write went behind a promise that its thread had read, or came after a read of: the run is no execution, whoever keeps it. */
    private boolean brokenPromise;

    /** Whether C2 may reorder plain loads (load scheduling, a part of the compiler layer). */
    private final boolean compiled;
    /** With {@link #compiled}: whether C2 may reorder the load at a load site ({@code Sandbox.loadScheduling(scope)}: its code's class). */
    private final java.util.function.IntPredicate compiledAt;

    /** What the JVM emits: which accesses are {@code LDAR}/{@code STLR}, which barrier each fence is. */
    private final Mapping mapping;

    Arm(
            Mapping mapping,
            Sites sites,
            java.util.function.Predicate<String> loaded,
            boolean loadBuffering,
            boolean compiled,
            java.util.function.IntPredicate compiledAt,
            int depth) {
        this.mapping = mapping;
        this.depth = depth;
        this.compiled = compiled;
        this.compiledAt = compiledAt;
        this.sites = sites;
        this.loaded = loaded;
        this.loadBuffering = loadBuffering;
        stamps.add(0.0);
    }

    private ThreadState state(Ctx ctx) {
        ThreadState known = threads.get(ctx.id()); // Nearly always: with no lambda made to look.
        return known != null ? known : threads.computeIfAbsent(ctx.id(), id -> new ThreadState(threads.size(), sites));
    }

    private static final Object ORDER = new nz.rd.determino.internal.engine.Op.Unsaid("the order of memory");

    /** Memory is one set of messages in timestamp order, and a write's timestamp is above those made before it. */
    @Override
    public Object order() {
        return ORDER;
    }

    @Override
    public boolean promiseBroken() {
        return brokenPromise || promised > 0;
    }

    /** A location's messages; a write the model didn't see (an initial value, unrewritten code) is visible to all. */
    @Override
    public void held(Object o, java.util.function.Consumer<Object> edge) {
        Map<String, Messages> fields = o == null ? statics : locations.get(o);
        if (fields != null) {
            for (Messages m : fields.values()) {
                for (Message message : m.list) {
                    if (message.value() != null) {
                        edge.accept(message.value());
                    }
                }
            }
        }
    }

    @Override
    public void collected() {
        if (promised > 0) {
            return;
        }
        global = append(); // A location's first message is its initial value, and what is older than this binds nothing.
        locations.clear();
        statics.clear();
        syncs.clear();
        for (ThreadState s : threads.values()) {
            s.coh.clear();
            s.barrierLag.clear();
            s.cohByPath.clear();
            s.forwards.clear();
            s.tracker.forget();
        }
    }

    private Messages messages(Object o, String field, Object actual) {
        Map<String, Messages> byField = o == null ? statics : locations.computeIfAbsent(o, HashMap::new);
        Messages m = byField.get(field);
        if (m == null) {
            m = new Messages();
            m.list.add(new Message(actual, 0, GLOBAL)); // The initial value, at the start of time.
            m.real = actual;
            byField.put(field, m);
        } else if (!Atomics.same(m.real, actual)) {
            Message unseen = m.unseen;
            m.unseen = null;
            if (unseen != null
                    && unseen.ts() > Math.max(m.list.get(m.list.size() - 1).ts(), m.floor)) {
                m.list.add(new Message(actual, unseen.ts(), GLOBAL, unseen.at()));
                ThreadState by = m.unseenBy;
                by.cohere(m, Math.max(by.coh.getOrDefault(m, 0.0), unseen.ts()), unseen.ts(), true);
            } else {
                double ts = append();
                m.list.add(new Message(actual, ts, GLOBAL));
                global = ts;
            }
            m.real = actual;
        } else {
            m.unseen = null; // That call left it as it was, and what changes it later is another.
        }
        return m;
    }

    /**
     * Each location gets its initial message, from before the write, and the write a place, as the thread's own plain stores
     * would have: after all others, or (a departure) ahead of stores its thread has made and nothing orders it after
     * ({@link #place}). All the call's have the one place, above all that its thread has read, as what is written may come of
     * it. {@link #messages} puts the value there when it is found.
     */
    @Override
    public void writesUnseen(Ctx ctx, Object array, Map<String, Object> elements) {
        ThreadState s = state(ctx);
        List<Messages> written = new ArrayList<>();
        elements.forEach((element, value) -> written.add(messages(array, element, value)));
        double bound = Math.max(Math.max(s.vrOld, s.vwNew), Math.max(global, s.deps.before(-1)));
        Double later = stamps.higher(bound);
        double ts = later == null ? Double.NaN : between(bound, later);
        if (Double.isNaN(ts)
                || ctx.choose("stores by the JDK's code", List.of("visible last", "visible before earlier stores"), 0.3)
                        == 0) {
            ts = append();
        } else {
            addStamp(ts);
        }
        s.vwOld = Math.max(s.vwOld, ts);
        for (Messages m : written) {
            m.unseen = new Message(null, ts, GLOBAL, ctx.now());
            m.unseenBy = s;
        }
    }

    private double append() {
        double ts = stamps.last() + 1;
        addStamp(ts);
        return ts;
    }

    private void addStamp(double ts) {
        stamps.add(ts);
        while (stamps.size() > STAMPS_KEPT) {
            stamps.pollFirst();
        }
    }

    // ---- reads ----

    private double readPre(ThreadState s, Object o, int[] sources, int site, Jmm.Mode mode) {
        Double dependency = o == null ? null : s.tracker.dependency(o, sources, site);
        double d = dependency == null ? 0 : dependency;
        s.deps.raise(d); // A load that might fault orders the stores after it.
        double pre = Math.max(Math.max(s.vrNew, global), d);
        if (mapping.load(mode).kind() == Mapping.Kind.ACQUIRE) {
            pre = Math.max(pre, s.vRel); // LDAR is ordered after an earlier STLR.
        }
        return pre;
    }

    /** A load with the barriers the mapping puts around it (none on AArch64; RISC-V's fences). */
    @Override
    public Object read(
            Ctx ctx,
            Object o,
            String field,
            Object actual,
            Jmm.Mode mode,
            int site,
            int[] sources,
            boolean initialising,
            String describe,
            String finalOf) {
        Mapping.Access access = mapping.load(mode);
        if (!initialising) {
            barrier(state(ctx), access.before());
        }
        Object v = load(ctx, o, field, actual, mode, site, sources, initialising, describe, finalOf);
        if (!initialising) {
            barrier(state(ctx), access.after());
        }
        return v;
    }

    private Object load(
            Ctx ctx,
            Object o,
            String field,
            Object actual,
            Jmm.Mode mode,
            int site,
            int[] sources,
            boolean initialising,
            String describe,
            String finalOf) {
        Messages m = messages(o, field, actual);
        ThreadState s = state(ctx);
        Object[] promise = s.promise;
        s.promise = null;
        if (initialising) {
            return observe(s, m, m.written(), m.written().ts(), mode, site, true)
                    .value();
        }
        double pre = readPre(s, o, sources, site, mode);
        // Compiled, two plain loads of one field through references C2 can't prove the same may be scheduled either
        // way round, back to the last compiler barrier (BasicJMM_05.SameRead): coherence binds per path, and past it.
        // A load in code with load scheduling off (it is on for other classes' code) is in program order, and its
        // path is recorded all the same: a scheduled load by that path doesn't go behind it.
        // One that doesn't say where its reference came from (a VarHandle's) may be through any: it is bound by every
        // path's reads, and binds every path's.
        String path = mode == Jmm.Mode.PLAIN && compiled
                ? (sources == null ? UNKNOWN_PATH : java.util.Arrays.toString(sources))
                : null;
        Map<String, Double> byPath = path == null ? Map.of() : s.cohByPath.getOrDefault(m, Map.of());
        double from = path == null || sources == null || !compiledAt.test(site)
                ? Math.max(pre, s.coh.getOrDefault(m, 0.0))
                : Math.max(
                        pre,
                        Math.max(
                                s.atBarrier(m),
                                Math.max(byPath.getOrDefault(path, 0.0), byPath.getOrDefault(UNKNOWN_PATH, 0.0))));
        List<Message> w = m.list;
        int start = 0;
        for (int i = w.size() - 1; i >= 0; i--) {
            if (w.get(i).ts() <= from) {
                start = i;
                break;
            }
        }
        if (m.staleStreak.getOrDefault(s.index, 0) >= Jmm.EVENTUAL_VISIBILITY) {
            start = w.size() - 1; // The latest message has reached this thread by now.
        }
        long cutoff = ctx.now() - VISIBLE_AFTER;
        for (int i = w.size() - 1; i > start; i--) {
            if (w.get(i).at() != Long.MIN_VALUE && w.get(i).at() <= cutoff) {
                start = i; // Written long enough ago to have reached this core: nothing older can be read.
                break;
            }
        }
        if (promise != null) {
            // Chosen before the step (promises): a message at the end of memory that some other thread has to write,
            // read as any other. If the location has one of this value already, it is that one.
            Message promised = null;
            for (Message message : w) {
                if (message.thread() == PROMISED && Atomics.same(message.value(), promise[0])) {
                    promised = message;
                }
            }
            if (promised == null) {
                promised = new Message(promise[0], append(), PROMISED);
                w.add(promised);
                m.promises++;
                this.promised++;
            }
            m.staleStreak.remove(s.index);
            readBy(s, m, path, promised);
            return observe(s, m, promised, pre, mode, site, false).value();
        }
        int pick = w.size() - 1;
        if (start < w.size() - 1) {
            List<String> values = new ArrayList<>();
            for (int i = w.size() - 1; i >= start; i--) {
                Object v = w.get(i).value();
                values.add(String.valueOf(
                        v == null || !AddressDependencies.carries(v)
                                ? v
                                : v.getClass().getSimpleName()));
            }
            pick = w.size() - 1 - ctx.choose("read of " + describe, values, 0.3);
        }
        if (pick < w.size() - 1) {
            m.staleStreak.merge(s.index, 1, Integer::sum);
        } else {
            m.staleStreak.remove(s.index);
        }
        readBy(s, m, path, w.get(pick));
        return observe(s, m, w.get(pick), pre, mode, site, false).value();
    }

    @Override
    public void readUnseen(Ctx ctx, Object o, String[] fields) {
        ThreadState s = state(ctx);
        for (Messages m :
                Model.named(o == null ? statics : locations.get(o), fields).values()) {
            Message made = m.written();
            double pre = readPre(s, o, null, -1, Jmm.Mode.OPAQUE);
            if (m.promises > 0 && promisedBetween(m, made.ts(), Math.max(pre, s.coh.getOrDefault(m, 0.0)))) {
                brokenPromise =
                        true; // As a read-modify-write: it reads what has been made, behind what its thread has seen.
            }
            m.staleStreak.remove(s.index);
            observe(s, m, made, pre, Jmm.Mode.OPAQUE, -1, false);
            if (AddressDependencies.carries(made.value())) {
                s.vrNew = Math.max(s.vrNew, Math.max(pre, made.ts()));
            }
        }
    }

    @Override
    public void readByTheJvm(Ctx ctx, Object o, String field) {
        ThreadState s = state(ctx);
        for (Messages m :
                Model.named(o == null ? statics : locations.get(o), new String[] {field}).values()) {
            Message made = m.written();
            double pre = readPre(s, o, null, -1, Jmm.Mode.PLAIN);
            if (m.promises > 0 && promisedBetween(m, made.ts(), Math.max(pre, s.coh.getOrDefault(m, 0.0)))) {
                brokenPromise = true; // As in readUnseen.
            }
            m.staleStreak.remove(s.index);
            readBy(s, m, compiled ? UNKNOWN_PATH : null, made);
            observe(s, m, made, pre, Jmm.Mode.PLAIN, -1, false);
        }
    }

    @Override
    public void handOver(Ctx ctx, Sites.HandOver call) {
        state(ctx).tracker.handOver(call);
    }

    @Override
    public void parameter(Ctx ctx, Object value, Sites.Parameter parameter) {
        state(ctx).tracker.parameter(value, parameter);
    }

    /** Later reads through the same path (null: not a compiled plain read) go no further back than {@code msg}. */
    private static void readBy(ThreadState s, Messages m, String path, Message msg) {
        if (path != null) {
            s.cohByPath.computeIfAbsent(m, k -> new HashMap<>()).merge(path, msg.ts(), Math::max);
        }
    }

    /** The thread's views after reading {@code msg} with pre-view {@code pre}. */
    private Message observe(
            ThreadState s, Messages m, Message msg, double pre, Jmm.Mode mode, int site, boolean initialising) {
        return observe(s, m, msg, pre, mode, mapping.load(mode).kind(), site, initialising);
    }

    /** @param kind what the instruction that reads orders */
    private Message observe(
            ThreadState s,
            Messages m,
            Message msg,
            double pre,
            Jmm.Mode mode,
            Mapping.Kind kind,
            int site,
            boolean initialising) {
        Forward own = initialising ? null : s.forwards.get(m);
        boolean forwarded = own != null && own.ts() == msg.ts() && !(own.exclusive() && kind == Mapping.Kind.ACQUIRE);
        double v = initialising ? msg.ts() : Math.max(pre, forwarded ? own.view() : msg.ts());
        // Not a plain load C2 moves: it binds every path after it.
        s.cohere(m, Math.max(s.coh.getOrDefault(m, 0.0), msg.ts()), msg.ts(), mode != Jmm.Mode.PLAIN || initialising);
        s.vrOld = Math.max(s.vrOld, v);
        if (kind != Mapping.Kind.PLAIN) {
            s.vrNew = Math.max(s.vrNew, v);
            s.vwNew = Math.max(s.vwNew, v);
        }
        if (!initialising) {
            m.floor = Math.max(m.floor, pre);
        }
        s.tracker.loaded(msg.value(), site, v);
        s.deps.loaded(site, v);
        return msg;
    }

    @Override
    public boolean promises(Ctx ctx, Object o, String field, Jmm.Mode mode, String describe) {
        if (!loadBuffering || mode != Jmm.Mode.PLAIN && mode != Jmm.Mode.OPAQUE) { // Both LDR.
            return false;
        }
        Map<String, Messages> byField = o == null ? statics : locations.get(o);
        List<Object> promisable = promisable(byField == null ? null : byField.get(field), field);
        if (promisable.isEmpty()) {
            return false;
        }
        int chosen = Promises.choose(ctx, describe, promisable, promisesOffered++);
        state(ctx).promise = chosen == 0 ? null : new Object[] {promisable.get(chosen - 1)};
        return chosen != 0;
    }

    /** The constants the program stores to this field that a read here may be promised: those not promised here already. */
    private List<Object> promisable(Messages m, String field) {
        List<Object> constants = sites.constants(field, loaded);
        if (constants.isEmpty() || m == null || m.promises == 0) {
            return constants;
        }
        List<Object> out = new ArrayList<>(constants);
        for (Message message : m.list) {
            if (message.thread() == PROMISED) {
                out.removeIf(c -> Atomics.same(c, message.value())); // That one is in memory, to be read as a message.
            }
        }
        return out;
    }

    /**
     * A plain store that keeps a promise: of this value, at this location, and above everything the store is
     * ordered after ({@code pre}) and everything its thread has seen of the location. True if it did.
     */
    private boolean keeps(Ctx ctx, ThreadState s, Messages m, Object value, double pre, double view) {
        if (m.promises == 0) {
            return false;
        }
        double bound = Math.max(pre, s.coh.getOrDefault(m, 0.0));
        // Only the location's last message: memory holds the last write made, so the last made has to be the last in
        // order.
        int i = m.list.size() - 1;
        Message message = m.list.get(i);
        if (message.thread() == PROMISED && Atomics.same(message.value(), value) && bound < message.ts()) {
            m.list.set(i, new Message(value, message.ts(), s.index, ctx.now()));
            m.promises--;
            promised--;
            written(s, m, message.ts(), Jmm.Mode.PLAIN, view, false);
            return true;
        }
        return false;
    }

    /** @param view what the store waits for: its dependencies */
    private void written(ThreadState s, Messages m, double ts, Jmm.Mode mode, double view, boolean exclusive) {
        s.forwards.put(m, new Forward(ts, view, exclusive));
        // No load of a location C2 can't rule out is moved above a store to it.
        s.cohere(m, Math.max(s.coh.getOrDefault(m, 0.0), ts), ts, true);
        s.vwOld = Math.max(s.vwOld, ts);
        if (mapping.store(mode).kind() == Mapping.Kind.RELEASE) {
            s.vRel = Math.max(s.vRel, ts); // For the LDARs after it. A plain store after a barrier holds none back.
        }
    }

    // ---- writes ----

    private double writePre(ThreadState s, Jmm.Mode mode, int site) {
        double pre =
                Math.max(Math.max(s.vwNew, s.deps.before(site)), global); // Its data, address and control dependencies.
        if (mapping.store(mode).kind() != Mapping.Kind.PLAIN) {
            pre = Math.max(pre, s.vwOld); // STLR, or a barrier before it: after everything before it.
        }
        return pre;
    }

    /** A store with the barriers the mapping puts around it (none on AArch64; RISC-V's fences). */
    @Override
    public Object write(
            Ctx ctx, Object o, String field, Object old, Object value, Jmm.Mode mode, boolean initialising, int site) {
        Mapping.Access access = mapping.store(mode);
        if (!initialising) {
            barrier(state(ctx), access.before());
        }
        Object r = store(ctx, o, field, old, value, mode, initialising, site);
        if (!initialising) {
            barrier(state(ctx), access.after());
        }
        return r;
    }

    private Object store(
            Ctx ctx, Object o, String field, Object old, Object value, Jmm.Mode mode, boolean initialising, int site) {
        Messages m = messages(o, field, old);
        ThreadState s = state(ctx);
        m.real = value;
        if (initialising) {
            // The class's initialisation lock publishes it. Where nothing has been stored yet it takes the initial
            // value's place, and orders nothing else: a run on reused classes, in which the JVM has run the
            // initialiser already, is then the same run (what is stored there later goes where it would have gone).
            if (m.promises == 0 && m.list.size() == 1 && m.list.get(0).ts() == 0) {
                m.list.set(0, new Message(value, 0, GLOBAL));
                return value;
            }
            double ts = append();
            m.list.add(new Message(value, ts, GLOBAL));
            global = ts;
            s.cohere(m, ts, ts, false);
            return value;
        }
        double pre = writePre(s, mode, site), view = s.deps.before(site);
        if ((mode == Jmm.Mode.PLAIN || mode == Jmm.Mode.OPAQUE) && keeps(ctx, s, m, value, pre, view)) {
            return value;
        }
        place(ctx, s, m, value, pre, view, mode, field, false);
        // Placed below later messages, it isn't what memory is to hold: the latest message written still is.
        m.real = m.written().value();
        return m.real;
    }

    /**
     * Puts a write above {@code pre} and what its thread has seen at its location: at the end of memory (the usual),
     * or in one of the gaps nearest it (a departure), below messages to other locations and below other threads'
     * messages to its own that no read has gone past (2+2W). Not below an initial or promised message, nor a
     * read-modify-write's. An {@code exclusive} one (a read-modify-write's own) goes right after the message it read.
     */
    private void place(
            Ctx ctx,
            ThreadState s,
            Messages m,
            Object value,
            double pre,
            double view,
            Jmm.Mode mode,
            String describe,
            boolean exclusive) {
        double seen = Math.max(Math.max(pre, s.coh.getOrDefault(m, 0.0)), Math.max(m.floor, m.exclusive));
        double bound = seen;
        double end = Double.POSITIVE_INFINITY; // An exclusive one goes below the message after the one it read.
        boolean ahead =
                false; // That one is only promised: many updates may come before it, so they stay near the one they
        // read.
        for (int i = m.list.size() - 1; exclusive && m.list.get(i) != updated(s, m); i--) {
            end = m.list.get(i).ts();
            ahead = m.list.get(i).thread() == PROMISED;
        }
        if (end < Double.POSITIVE_INFINITY && Double.isNaN(between(seen, end))) {
            brokenPromise = true; // Only a promise can be there: whoever keeps it comes between the two.
            end = Double.POSITIVE_INFINITY;
        }
        for (int i = m.list.size() - 1; !exclusive && i >= 0; i--) {
            Message x = m.list.get(i);
            if (x.ts() <= seen) {
                break;
            }
            if (x.thread() < 0 || x.thread() == s.index) {
                bound = x.ts();
                break;
            }
        }
        // The gaps a store may go in, each just below a timestamp: the latest few, whatever their locations; and
        // further
        // back, just below each of its own location's messages that it may go before (coherence order far from the
        // order of execution, with the stores to other locations as they are around it).
        List<Double> below = new ArrayList<>();
        List<String> options = new ArrayList<>();
        options.add(end < Double.POSITIVE_INFINITY ? "visible just before the next" : "visible last");
        Iterator<Double> it = stamps.headSet(end, false).descendingIterator();
        while (it.hasNext() && below.size() <= WINDOW) {
            double ts = it.next();
            if (ts <= bound) {
                break;
            }
            below.add(ts);
            options.add("visible before " + below.size() + " later write(s)");
        }
        double deepest = below.isEmpty() ? Double.POSITIVE_INFINITY : below.get(below.size() - 1);
        for (int i = m.list.size() - 1; !exclusive && i >= 0 && below.size() < depth; i--) {
            Message x = m.list.get(i);
            if (x.ts() <= bound) {
                break;
            }
            if (x.ts() < deepest) {
                below.add(x.ts());
                options.add("visible before " + AddressDependencies.shown(x.value()) + " (written earlier)");
            }
        }
        double ts;
        int choice = below.isEmpty() ? 0 : ctx.choose("store to " + describe, options, 0.3);
        if (choice == 0 && end == Double.POSITIVE_INFINITY) {
            ts = append();
        } else {
            ts = between(bound, choice == 0 ? end : below.get(choice - 1), choice == 0 && ahead ? 1.0 / 64 : 0.5);
            if (Double.isNaN(ts) && end < Double.POSITIVE_INFINITY) {
                ts = between(bound, end); // Checked above.
            }
            if (Double.isNaN(ts)) {
                ts = append(); // Out of precision: no room in that gap.
            } else {
                addStamp(ts);
            }
        }
        put(ctx, s, m, value, ts, view, mode, exclusive);
    }

    /** A timestamp just below {@code hi}, above {@code bound} and every other message below {@code hi}: NaN if there is no room. */
    private double between(double bound, double hi) {
        return between(bound, hi, 0.5);
    }

    /** @param part how much of the gap it leaves below it */
    private double between(double bound, double hi, double part) {
        Double lower = stamps.lower(hi);
        double lo = Math.max(bound, lower == null ? 0 : lower), ts = lo + (hi - lo) * part;
        return ts > lo && ts < hi ? ts : Double.NaN;
    }

    private void put(
            Ctx ctx,
            ThreadState s,
            Messages m,
            Object value,
            double ts,
            double view,
            Jmm.Mode mode,
            boolean exclusive) {
        int at = m.list.size();
        while (at > 0 && m.list.get(at - 1).ts() > ts) {
            at--;
        }
        m.list.add(at, new Message(value, ts, s.index, ctx.now()));
        if (exclusive) {
            m.exclusive = ts;
        }
        if (m.list.size() > 2 * depth) {
            m.list.subList(0, Math.min(m.list.size() - depth, m.writtenAt())).clear(); // One that is made stays.
        }
        m.real = m.written().value();
        written(s, m, ts, mode, view, exclusive);
    }

    /**
     * A read-modify-write comes right after the message it reads: the latest written, or (a departure) an older one, if every
     * message since could have been placed after it had it been made first ({@link #place}): those of other threads, above all
     * that it is ordered after and that its thread has seen, and none a read-modify-write's. A store waits in its core's
     * buffer while later ones go ahead, and an atomic operation elsewhere doesn't wait for it.
     */
    @Override
    public Object toUpdate(
            Ctx ctx, Object o, String field, Object actual, Jmm.Mode mode, boolean initialising, String describe) {
        ThreadState s = state(ctx);
        s.update = null;
        if (initialising) {
            return actual;
        }
        Messages m = messages(o, field, actual);
        List<Message> w = m.list;
        if (w.size() == 1 || m.staleStreak.getOrDefault(s.index, 0) >= Jmm.EVENTUAL_VISIBILITY) {
            m.staleStreak.remove(s.index);
            return actual;
        }
        Mapping.Rmw rmw = mapping.rmw(mode);
        barrier(s, rmw.before()); // Once more in readModifyWrite, which changes nothing.
        double seen = Math.max(
                Math.max(readPre(s, o, null, -1, reads(rmw)), writePre(s, writes(rmw), -1)),
                Math.max(s.coh.getOrDefault(m, 0.0), Math.max(m.floor, m.exclusive)));
        long cutoff = ctx.now() - VISIBLE_AFTER;
        List<Message> older = new ArrayList<>();
        int from = m.writtenAt();
        for (int i = from; i >= 1 && from - i < depth; i--) {
            Message x = w.get(i), before = w.get(i - 1);
            boolean made = x.thread() != PROMISED;
            if (x.ts() <= seen
                    || made && (x.thread() < 0 || x.thread() == s.index || x.at() <= cutoff)
                    || Double.isNaN(between(Math.max(seen, before.ts()), x.ts()))) {
                break;
            }
            if (before.thread() != PROMISED) {
                older.add(before);
            }
        }
        if (older.isEmpty()) {
            m.staleStreak.remove(s.index);
            return actual;
        }
        List<String> options = new ArrayList<>();
        options.add("last");
        for (Message x : older) {
            options.add("right after " + AddressDependencies.shown(x.value()));
        }
        int chosen = ctx.choose("coherence order of the update of " + describe, options, 0.3);
        if (chosen == 0) {
            m.staleStreak.remove(s.index);
            return actual;
        }
        m.staleStreak.merge(s.index, 1, Integer::sum); // As with a read: not for ever, in a loop that tries again.
        s.update = older.get(chosen - 1);
        return s.update.value();
    }

    @Override
    public void notUpdated(Ctx ctx) {
        state(ctx).update = null;
    }

    /** Whether a write at {@code m} later than {@code after}, and no later than {@code upTo}, is only promised. */
    private static boolean promisedBetween(Messages m, double after, double upTo) {
        for (int i = m.list.size() - 1; i >= 0 && m.list.get(i).ts() > after; i--) {
            if (m.list.get(i).ts() <= upTo && m.list.get(i).thread() == PROMISED) {
                return true;
            }
        }
        return false;
    }

    /** The message that a read-modify-write of {@code s} reads. */
    private static Message updated(ThreadState s, Messages m) {
        return s.update != null ? s.update : m.written();
    }

    /**
     * The mode whose load orders before it what this one's does: LDAXR as LDAR, a volatile read's. Not one, it is still no load
     * the compiler moves: OPAQUE binds the thread's later reads, by any path.
     */
    private static Jmm.Mode reads(Mapping.Rmw rmw) {
        return rmw.read() == Mapping.Kind.ACQUIRE ? Jmm.Mode.VOLATILE : Jmm.Mode.OPAQUE;
    }

    /** STLXR is as STLR, a volatile store's; a setRelease is none. */
    private static Jmm.Mode writes(Mapping.Rmw rmw) {
        return rmw.releases() ? Jmm.Mode.VOLATILE : Jmm.Mode.PLAIN;
    }

    /**
     * Reads the latest message (or the one {@link #toUpdate} chose) and writes right after it, in every mode: an exclusive pair, {@code LDAXR} if the mode
     * acquires ({@code LDXR} if not), {@code STLXR} if it releases ({@code STXR} if not); or one atomic instruction, where
     * the mapping has them ({@link Mapping#HOTSPOT_AARCH64_LSE}).
     */
    @Override
    public Object readModifyWrite(
            Ctx ctx,
            Object o,
            String field,
            Object before,
            Object after,
            boolean wrote,
            Jmm.Mode mode,
            int site,
            boolean initialising,
            String describe) {
        Messages m = messages(o, field, before);
        ThreadState s = state(ctx);
        if (initialising) {
            observe(s, m, m.written(), m.written().ts(), Jmm.Mode.VOLATILE, site, true);
            if (wrote) {
                write(ctx, o, field, before, after, Jmm.Mode.VOLATILE, true, -1);
            }
            return after;
        }
        if (m.promises > 0 && s.coh.getOrDefault(m, 0.0) > m.written().ts()) {
            brokenPromise = true; // It reads what has been made, behind what its thread has read.
        }
        Mapping.Rmw rmw = mapping.rmw(mode);
        barrier(s, rmw.before());
        Jmm.Mode reads = reads(rmw), writes = writes(rmw);
        double pre = readPre(s, o, null, -1, reads);
        if (m.promises > 0 && promisedBetween(m, updated(s, m).ts(), pre)) {
            brokenPromise = true; // Nor behind what it comes after: a lock's last holder may have read the promise.
        }
        Message read = observe(s, m, updated(s, m), pre, reads, rmw.read(), site, false);
        if (wrote) {
            double v = Math.max(pre, read.ts());
            double view = Math.max(s.deps.before(-1), v);
            place(ctx, s, m, after, Math.max(writePre(s, writes, -1), v), view, writes, describe, true);
            if (rmw.storeFirst()) {
                double ts = s.coh.get(m);
                s.vrNew = Math.max(s.vrNew, ts);
                s.vwNew = Math.max(s.vwNew, ts);
            }
        }
        barrier(s, rmw.after());
        s.update = null;
        return wrote ? m.real : before;
    }

    // ---- synchronisation ----

    /** A release store to the synchronising object: above everything before it. */
    @Override
    public void release(Ctx ctx, Object sync) {
        ThreadState s = state(ctx);
        syncs.merge(sync, Math.max(s.vrOld, s.vwOld), Math::max);
    }

    /** An acquire read of it: everything after is ordered after the release. */
    @Override
    public void acquire(Ctx ctx, Object sync) {
        Double v = syncs.get(sync);
        if (v != null) {
            ThreadState s = state(ctx);
            s.vrNew = Math.max(s.vrNew, v);
            s.vwNew = Math.max(s.vwNew, v);
            s.vrOld = Math.max(s.vrOld, v);
        }
    }

    /** By synchronising object, what the loads that looked at it came after. */
    private final Map<Object, Double> looks = new IdentityHashMap<>();

    /** An {@code LDAR}: after the thread's earlier {@code STLR}s and barriers, and so is a store that it didn't see. */
    @Override
    public void looked(Ctx ctx, Object state) {
        monitorEntered(ctx);
        looks.merge(state, state(ctx).vrNew, Math::max);
    }

    /** The store that changes it comes after what looked at it before; what the thread does next waits for that store at a barrier. */
    @Override
    public void changed(Ctx ctx, Object state) {
        ThreadState s = state(ctx);
        s.vwOld = Math.max(s.vwOld, looks.getOrDefault(state, 0.0));
    }

    /** Entered by an {@code LDAXR}, whichever way it is locked: like any {@code LDAR}, after the thread's earlier {@code STLR}s. */
    @Override
    public void monitorEntered(Ctx ctx) {
        ThreadState s = state(ctx);
        s.vrNew = Math.max(s.vrNew, s.vRel);
        s.vwNew = Math.max(s.vwNew, s.vRel);
        s.vrOld = Math.max(s.vrOld, s.vRel);
    }

    /** Left by an {@code STLXR} or an {@code STLR}: a release store, for the {@code LDAR}s after it, above everything before it. */
    @Override
    public void monitorLeft(Ctx ctx) {
        ThreadState s = state(ctx);
        s.vRel = Math.max(s.vRel, Math.max(s.vrOld, s.vwOld));
    }

    @Override
    public void started(Ctx parent, Ctx child) {
        double v = state(parent).all();
        state(child).raiseAll(v);
    }

    @Override
    public void joined(Ctx joiner, Ctx ended) {
        state(joiner).raiseAll(state(ended).all());
    }

    /** The {@code DMB ISHST} HotSpot places at a constructor's end: final fields are visible before the reference. */
    @Override
    public void freeze(Ctx ctx, Object o, String declaringClass, boolean initialising) {
        barrier(state(ctx), mapping.constructorEnd());
    }

    @Override
    public void fence(Ctx ctx, Fence fence) {
        barrier(state(ctx), mapping.fence(fence));
    }

    /**
     * A barrier as the pairs it orders, RISC-V's {@code fence pred,succ} in general: later reads (writes) are raised
     * to what earlier reads and writes it orders them after reached. {@code DMB ISH} is (rw, rw), {@code DMB ISHLD}
     * (r, rw), {@code DMB ISHST} (w, w).
     */
    private static void barrier(ThreadState s, Mapping.Barrier b) {
        if (b == Mapping.Barrier.FULL) { // DMB ISH: everything later after everything earlier.
            double v = s.all();
            s.vrNew = v;
            s.vwNew = v;
            return;
        }
        double toReads = Math.max(b.loadLoad ? s.vrOld : 0, b.storeLoad ? s.vwOld : 0);
        double toWrites = Math.max(b.loadStore ? s.vrOld : 0, b.storeStore ? s.vwOld : 0);
        s.vrNew = Math.max(s.vrNew, toReads);
        s.vwNew = Math.max(s.vwNew, toWrites);
    }

    /** The path of a read whose reference has no known source. */
    private static final String UNKNOWN_PATH = "?";

    /** A compiler barrier: no later load is scheduled above it, so what was seen by then binds every path. */
    @Override
    public void compilerBarrier(Ctx ctx) {
        if (compiled) {
            ThreadState s = state(ctx);
            // New maps rather than clear(): an IdentityHashMap's clear() costs its capacity, however few it holds.
            if (!s.barrierLag.isEmpty()) {
                s.barrierLag = new IdentityHashMap<>();
            }
            if (!s.cohByPath.isEmpty()) {
                s.cohByPath = new IdentityHashMap<>();
            }
        }
    }

    @Override
    public boolean parkingSynchronises() {
        return true;
    }
}

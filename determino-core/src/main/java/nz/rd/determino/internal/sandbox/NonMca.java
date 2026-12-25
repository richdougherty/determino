package nz.rd.determino.internal.sandbox;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import nz.rd.determino.internal.engine.Ctx;

/**
 * A CPU that is not multi-copy atomic (ARMv7-A, POWER), with the barriers a JVM puts around each access taken from a
 * {@link Mapping}: {@link Mapping#HOTSPOT_ARM32} or {@link Mapping#HOTSPOT_PPC64}. A write reaches each other core in
 * its own time, so two readers may see two writes in opposite orders (IRIW), and a write seen by one thread may not
 * yet be seen by a third that sees what the first wrote next (WRC), unless a barrier orders them. After the axiomatic
 * ARMv7/POWER model of Alglave et al. ("Herding cats", TOPLAS 2014), as views:
 *
 * <ul>
 *   <li>Each location keeps its writes in coherence order (execution order, or, a departure, before a few later
 *       writes by other threads that the writer hasn't seen: 2+2W). Each thread reads coherently: never a write
 *       older than one it has read or written there.</li>
 *   <li>A <em>view</em> is, per location, the oldest write a read may still return. A thread's floor view bounds all
 *       its reads; a load's dependent loads (an address dependency) are bounded by what the write it read carries.</li>
 *   <li>A barrier is cumulative for what it orders: a load-load or load-store one raises the thread's floor to what it
 *       has seen (read, made, or been made to see), and a load-store or store-store one makes each later write carry
 *       it, so a thread that reads such a write and is then ordered after that read (a barrier, an address
 *       dependency) sees at least that view. A write that depends, by data or control, on a read of a carrying write
 *       carries it on too (B-cumulativity: ISA2).</li>
 *   <li>Only a full barrier ({@code DMB}, POWER's {@code sync}) is also sequentially consistent with other full ones:
 *       what a thread has seen before one, a thread after a later one sees (SB, IRIW, RWC with barriers), as in
 *       {@link Jmm}'s full fences. POWER's {@code lwsync} orders every pair but store-load and isn't: SB and IRIW stay
 *       allowed across it.</li>
 *   <li>A full barrier before an access (ARMv7's {@code DMB; STR} for a release or volatile store, POWER's
 *       {@code sync; ld} for a volatile load) is a step of its own ({@link #splitsBarrierBefore}): its place among
 *       full barriers may come before the access's place in memory. Taken in the access's step, R and RWC with
 *       release stores and acquire loads were forbidden on ARMv7, which herd7 allows.</li>
 * </ul>
 *
 * <p>The mappings: HotSpot on ARMv7 has no acquire or release instructions, and puts a {@code DMB} after volatile and
 * acquire loads, before release stores and around volatile ones, around read-modify-writes as their mode orders, for
 * every fence but {@code storeStoreFence} ({@code DMB ISHST}, as at a constructor's end). HotSpot on PPC64 puts
 * {@code sync} <em>before</em> a volatile load and nothing after a volatile store; {@code twi; isync} after a volatile
 * or acquire load and {@code isync} after such a read-modify-write (ordering, but not cumulative); and {@code lwsync}
 * for release, every fence but {@code fullFence}, monitor exit and constructor ends (those that wrote a volatile field
 * too). Plain and opaque accesses are plain loads and stores. A start is a full barrier for the thread that makes it;
 * the thread it starts, and one that joins an ended thread, sees what the other had seen, and no more.
 *
 * <p>Approximations, on the strong side: dependencies are per load site and object (as for {@link Arm}); a barrier
 * with store-load alone is a full one; a read is not ordered after an earlier read by a control dependency alone, as
 * on the hardware (no {@code ISB} or {@code isync} is modelled); POWER's read of a store still speculative (PPOCA) is
 * not modelled. On the weak side, for POWER: a constructor's barrier after a volatile write is placed only where it
 * writes its own class's volatile field (HotSpot's counts any).
 *
 * <p>Load buffering, if the scenario asks for it, by promises as {@link Jmm} has them: a plain read of a field may
 * return a constant some store writes to it, kept by a later plain store of that value by another thread that
 * isn't ordered after the read (by dependencies, load-store barriers and what other threads read, and by way of other
 * promises: {@link Promises.Order}) and hasn't been made to see it (a barrier after reading it, or a write that carried
 * it). A write bound by a view keeps no promise whose reader has passed a load-store barrier since its read, or has made
 * a write that derives from it: that write was placed without the view. Nor one that would carry a later write than some
 * read returned whose address came of the promise.
 */
final class NonMca implements Model {
    /**
     * How many of a location's latest writes a read may go back over, or a write be placed before, as the run has it
     * ({@code Sandbox.historyDepth}).
     */
    private final int depth;

    private static final int EVERYONE = -1;
    private static final int PROMISED = -2;
    private static final long STRIDE = 1L << 20;

    /**
     * Per location, the oldest write (by {@code seq}) a read may return. Immutable: a persistent 32-way trie over the
     * locations' numbers ({@link History#id}), so a thread's view after one more read shares all but one path with
     * the view before it, and joining or comparing two views skips what they share. (A copied map made a thread's
     * scan of a large array quadratic: ArrayScanCostTest.)
     */
    static final class View {
        private static final int BITS = 5;
        private static final int WIDTH = 1 << BITS;
        private static final int MASK = WIDTH - 1;
        static final View NONE = new View(null, 0);
        /** Slots copied making views, over the JVM's life: what ArrayScanCostTest counts (tests run one at a time). */
        static long slotsCopied;

        /** A leaf is a {@code long[WIDTH]} (-1 where unset), an inner node an {@code Object[WIDTH]}; null is empty. */
        private final Object root;
        /** How far the root's index is shifted: 0 when the root is a leaf. */
        private final int shift;

        private View(Object root, int shift) {
            this.root = root;
            this.shift = shift;
        }

        boolean isEmpty() {
            return root == null;
        }

        long get(History location) {
            return get(location.id);
        }

        private long get(int id) {
            if (root == null || (shift + BITS < 32 && id >>> (shift + BITS) != 0)) {
                return -1;
            }
            Object n = root;
            for (int sh = shift; sh > 0; sh -= BITS) {
                n = ((Object[]) n)[(id >>> sh) & MASK];
                if (n == null) {
                    return -1;
                }
            }
            return ((long[]) n)[id & MASK];
        }

        /** Whether it is the same at each of {@code locations}. */
        boolean same(View o, List<History> locations) {
            for (History l : locations) {
                if (get(l) != o.get(l)) {
                    return false;
                }
            }
            return true;
        }

        View with(History location, long seq) {
            int id = location.id;
            if (get(id) >= seq) {
                return this;
            }
            View v = this;
            while (v.shift + BITS < 32 && id >>> (v.shift + BITS) != 0) {
                v = v.grown();
            }
            return new View(with(v.root, v.shift, id, seq), v.shift);
        }

        private static Object with(Object n, int sh, int id, long seq) {
            slotsCopied += WIDTH;
            if (sh == 0) {
                long[] leaf = n == null ? emptyLeaf() : ((long[]) n).clone();
                leaf[id & MASK] = seq;
                return leaf;
            }
            Object[] inner = n == null ? new Object[WIDTH] : ((Object[]) n).clone();
            int i = (id >>> sh) & MASK;
            inner[i] = with(inner[i], sh - BITS, id, seq);
            return inner;
        }

        private static long[] emptyLeaf() {
            long[] leaf = new long[WIDTH];
            java.util.Arrays.fill(leaf, -1L);
            return leaf;
        }

        /** The same view under a root one level higher. */
        private View grown() {
            if (root == null) {
                return new View(null, shift + BITS);
            }
            Object[] inner = new Object[WIDTH];
            inner[0] = root;
            return new View(inner, shift + BITS);
        }

        boolean covers(View o) {
            if (o.root == null || o == this) {
                return true;
            }
            View a = this;
            View b = o;
            while (a.shift < b.shift) {
                a = a.grown();
            }
            while (b.shift < a.shift) {
                b = b.grown();
            }
            return covers(a.root, b.root, a.shift);
        }

        private static boolean covers(Object x, Object y, int sh) {
            if (y == null || x == y) {
                return true;
            }
            if (x == null) {
                return false; // A node holds at least one write.
            }
            if (sh == 0) {
                long[] a = (long[]) x;
                long[] b = (long[]) y;
                for (int i = 0; i < WIDTH; i++) {
                    if (a[i] < b[i]) {
                        return false;
                    }
                }
                return true;
            }
            Object[] a = (Object[]) x;
            Object[] b = (Object[]) y;
            for (int i = 0; i < WIDTH; i++) {
                if (!covers(a[i], b[i], sh - BITS)) {
                    return false;
                }
            }
            return true;
        }

        static View join(View a, View b) {
            if (a == null || a.root == null) {
                return b == null ? NONE : b;
            }
            if (b == null || b.root == null || a == b) {
                return a;
            }
            while (a.shift < b.shift) {
                a = a.grown();
            }
            while (b.shift < a.shift) {
                b = b.grown();
            }
            Object r = join(a.root, b.root, a.shift);
            return r == a.root ? a : r == b.root ? b : new View(r, a.shift);
        }

        /** The two nodes' join: {@code x} or {@code y} itself where it already covers the other. */
        private static Object join(Object x, Object y, int sh) {
            if (y == null || x == y) {
                return x;
            }
            if (x == null) {
                return y;
            }
            if (sh == 0) {
                long[] a = (long[]) x;
                long[] b = (long[]) y;
                boolean aCovers = true;
                boolean bCovers = true;
                for (int i = 0; i < WIDTH; i++) {
                    aCovers &= a[i] >= b[i];
                    bCovers &= b[i] >= a[i];
                }
                if (aCovers) {
                    return a;
                }
                if (bCovers) {
                    return b;
                }
                slotsCopied += WIDTH;
                long[] m = new long[WIDTH];
                for (int i = 0; i < WIDTH; i++) {
                    m[i] = Math.max(a[i], b[i]);
                }
                return m;
            }
            Object[] a = (Object[]) x;
            Object[] b = (Object[]) y;
            Object[] m = null;
            boolean allB = true;
            for (int i = 0; i < WIDTH; i++) {
                Object j = join(a[i], b[i], sh - BITS);
                allB &= j == b[i];
                if (j != a[i]) {
                    if (m == null) {
                        slotsCopied += WIDTH;
                        m = a.clone();
                    }
                    m[i] = j;
                }
            }
            return m == null ? a : allB ? b : m;
        }
    }

    /** A read of {@code h} that returned the write {@code seq}. */
    private record Returned(History h, long seq) {}

    private static final class Promise {
        final long bit;
        /** The reads whose address came of it: each is after whatever keeps it carries, so that carries no later write there. */
        final List<Returned> dependent = new ArrayList<>();
        /** Thread index, its barrier count at the read. */
        final List<int[]> readers = new ArrayList<>();
        /** Whether a write deriving from it has been made: it would be after whatever keeps it carries. */
        boolean derivedWrites;
        /** What the write that kept it carries, and is bound by: so are the writes after a read of it. */
        View carries = View.NONE;

        View coBound = View.NONE;

        Promise(int id) {
            bit = 1L << id;
        }
    }

    /**
     * @param carries what a thread that reads it and is then ordered after the read sees at least
     * @param coBound what writes after it in coherence order must be placed after, by propagation (Herding cats'
     *     acyclic co ∪ prop): what it carries, what its writer's barriers passed on of the writes its thread's
     *     writes were placed after, and the same of the write it was placed after itself. Only write placement reads
     *     it, never a read: R+lwsync+sync stays allowed.
     */
    private record Write(
            Object value, int thread, long seq, View carries, long derives, Promise promise, View coBound) {
        Write(Object value, int thread, long seq, View carries, long derives, Promise promise) {
            this(value, thread, seq, carries, derives, promise, View.NONE);
        }
    }

    private static final class History {
        /** Its number in the run's model, from 0: its key in a {@link View}. */
        final int id;

        final List<Write> writes = new ArrayList<>();
        final Map<Integer, Integer> staleStreak = new HashMap<>();
        long nextSeq;
        Object real;
        boolean seen;
        int promises;
        /** The last read-modify-write's write: nothing goes between it and the write it read. */
        long lastExclusive = -1;

        History(int id) {
            this.id = id;
        }

        long next() {
            return nextSeq += STRIDE;
        }

        int written() {
            for (int i = writes.size() - 1; ; i--) {
                if (writes.get(i).thread() != PROMISED) {
                    return i;
                }
            }
        }
    }

    private static final class ThreadState {
        final int index;
        /** Per location, the latest write it has read or made there (coherence). */
        final Map<History, Long> coh = new IdentityHashMap<>();
        /** What all its later reads and writes are bounded by: what barriers, acquires, starts and joins made it see. */
        View floor = View.NONE;
        /** Everything it has seen: what it read and made, and what those writes carried. A barrier passes it on. */
        View observed = View.NONE;
        /** What its writes carry: its view at its last barrier; null before any. */
        View release;
        /** The {@code coBound}s of the writes it read or was placed after in coherence order. */
        View coSeen = View.NONE;
        /** What its later writes must be placed after by propagation: {@link #coSeen} at its last store-store barrier. */
        View coRelease;
        /**
         * What its later writes must be placed after as another thread published it to this one ({@link #receive}). Apart
         * from {@link #coRelease}, as it doesn't stop a write from keeping a promise ({@link #keeps}): every started thread
         * has one, and none would.
         */
        View received = View.NONE;
        /** What its writes carry by their data and control dependencies (B-cumulativity). */
        final WriteDependencies<View> carriedByDeps;
        /** The promises each of its writes is ordered after: by its dependencies, and its load-store barriers. */
        final WriteDependencies<Long> derives;

        final AddressDependencies<View> tracker;
        /** The promises each of its reads' addresses came of. Told nothing until the run has one. */
        final AddressDependencies<Long> early;
        Object[] promise;
        int barriers;
        /** Its next access's leading barrier has been taken in a step of its own ({@link #barrierBefore}). */
        boolean beforeTaken;
        /** What its read-modify-writes have read, and what that carried: see {@link Mapping#updatesReadInOrder}. */
        View updated = View.NONE;

        ThreadState(int index, Sites sites) {
            this.index = index;
            this.tracker = new AddressDependencies<>(sites, View.NONE, View::join);
            this.early = new AddressDependencies<>(sites, 0L, (a, b) -> a | b);
            this.carriedByDeps = new WriteDependencies<>(sites, View.NONE, View::join);
            this.derives = new WriteDependencies<>(sites, 0L, (a, b) -> a | b);
        }
    }

    private final Map<String, ThreadState> threads = new HashMap<>();
    private final List<ThreadState> byIndex = new ArrayList<>();
    private final WeakIdentityMap<Map<String, History>> histories = new WeakIdentityMap<>();
    private final Map<String, History> statics = new HashMap<>();
    private final WeakIdentityMap<View> syncs = new WeakIdentityMap<>();
    /** What each lock's holders so far bind the writes of the next to follow ({@link ThreadState#coRelease}). */
    private final WeakIdentityMap<View> syncBounds = new WeakIdentityMap<>();
    /** What every barrier so far has seen: a thread past a later barrier sees it too (barriers are SC). */
    private View barriers = View.NONE;
    /** The locations where a write has been placed before others: few, and only theirs need {@link #boundAt} followed. */
    private final List<History> placedBefore = new ArrayList<>();
    /** How many locations have a history: the next one's {@link History#id}. */
    private int historyCount;

    private final Sites sites;
    private final java.util.function.Predicate<String> loaded;
    private final boolean loadBuffering;
    private final Promises.Order promiseOrder = new Promises.Order();
    /** The promises each lock was released after, as bits; none where absent. */
    private final WeakIdentityMap<Long> syncPromises = new WeakIdentityMap<>();

    private int promisesMade;
    private final List<Promise> promisesRead = new ArrayList<>();
    private int promisesOpen;
    /** How many reads were offered one ({@link Promises#chance}). */
    private int promisesOffered;
    /** A read-modify-write went behind a promise its thread had read: the run is no execution, whoever keeps it. */
    private boolean brokenPromise;

    /** What the JVM emits for each access, fence and synchronisation: which barriers, where. */
    private final Mapping mapping;

    NonMca(
            Mapping mapping,
            Sites sites,
            java.util.function.Predicate<String> loaded,
            boolean loadBuffering,
            int depth) {
        this.mapping = mapping;
        this.depth = depth;
        this.sites = sites;
        this.loaded = loaded;
        this.loadBuffering = loadBuffering;
    }

    @Override
    public boolean promiseBroken() {
        return brokenPromise || promisesOpen > 0;
    }

    @Override
    public boolean parkingSynchronises() {
        return true;
    }

    private ThreadState state(Ctx ctx) {
        ThreadState known = threads.get(ctx.id()); // Nearly always: with no lambda made to look.
        return known != null
                ? known
                : threads.computeIfAbsent(ctx.id(), id -> {
                    ThreadState t = new ThreadState(byIndex.size(), sites);
                    byIndex.add(t);
                    return t;
                });
    }

    @Override
    public void held(Object o, java.util.function.Consumer<Object> edge) {
        Map<String, History> fields = o == null ? statics : histories.get(o);
        if (fields != null) {
            for (History h : fields.values()) {
                for (Write w : h.writes) {
                    if (w.value() != null) {
                        edge.accept(w.value());
                    }
                }
            }
        }
    }

    @Override
    public void collected() {
        if (promisesOpen > 0) {
            return;
        }
        histories.clear();
        statics.clear();
        syncs.clear();
        syncBounds.clear();
        syncPromises.clear();
        placedBefore.clear();
        unseen.clear();
        for (ThreadState s : threads.values()) {
            s.coh.clear();
            s.tracker.forget();
            s.early.forget();
        }
    }

    /** What a write by the JDK's code brings along, as {@link Write} has it. */
    private record Unseen(View carries, View coBound) {}

    /** By array that such code writes: that of the threads that called it. */
    private final WeakIdentityMap<Unseen> unseen = new WeakIdentityMap<>();

    @Override
    public void writesUnseen(Ctx ctx, Object array, Map<String, Object> elements) {
        elements.forEach((element, value) -> history(array, element, value));
        ThreadState s = state(ctx);
        before(s, mapping.store(Jmm.Mode.PLAIN));
        unseen.merge(
                array,
                new Unseen(s.release, View.join(s.release, s.coRelease)),
                (a, b) -> new Unseen(View.join(a.carries(), b.carries()), View.join(a.coBound(), b.coBound())));
    }

    private History history(Object o, String field, Object actual) {
        History h = o == null
                ? statics.computeIfAbsent(field, k -> new History(historyCount++))
                : histories
                        .computeIfAbsent(o, HashMap::new)
                        .computeIfAbsent(field, k -> new History(historyCount++));
        if (!h.seen || !Atomics.same(h.real, actual)) {
            // A write the model didn't see (an initial value, unrewritten code): in memory, seen by everyone.
            Unseen by = h.seen ? unseen.get(o) : null;
            h.writes.add(
                    by == null
                            ? new Write(actual, EVERYONE, h.next(), View.NONE, 0, null)
                            : new Write(actual, EVERYONE, h.next(), by.carries(), 0, null, by.coBound()));
            h.real = actual;
            h.seen = true;
        }
        return h;
    }

    // ---- barriers ----

    /** {@code DMB ISH}: what it has seen reaches everyone before its later writes, and it sees what earlier barriers saw. */
    private void dmb(ThreadState s) {
        barriers = View.join(barriers, s.observed);
        s.observed = View.join(s.observed, barriers);
        s.floor = View.join(s.floor, s.observed);
        s.release = s.observed;
        s.coRelease = View.join(s.coRelease, s.coSeen);
        s.barriers++;
        s.derives.fence();
    }

    /**
     * What another thread published to this one through {@code view} (a lock, a start, a join, a class's
     * initialisation): it sees at least that from now on, and passes it on at its barriers. Unlike {@link #dmb} it
     * doesn't take what unrelated barriers saw: a start or a class initialisation check orders nothing else.
     *
     * @param coBound what that thread's writes had to follow: this one's have to as well
     */
    private static void receive(ThreadState s, View view, View coBound) {
        if (view != null) {
            s.observed = View.join(s.observed, view);
            s.floor = View.join(s.floor, view);
            s.coSeen = View.join(s.coSeen, coBound);
            s.received = View.join(View.join(s.received, coBound), view);
        }
    }

    /** {@code DMB ISHST}: its earlier writes, and what they carried, reach everyone before its later ones. */
    private void dmbSt(ThreadState s) {
        s.release = View.join(s.release, s.observed);
        s.coRelease = View.join(s.coRelease, s.coSeen);
    }

    /**
     * A barrier, as the pairs it orders. One with store-load is a full one ({@link #dmb}: POWER's {@code sync}); one
     * without (POWER's {@code lwsync}, {@code DMB ISHST}) orders what it orders cumulatively but takes nothing from
     * other barriers, so SB and IRIW stay allowed across it. Load-load or load-store: the thread's later accesses are
     * bounded by everything it has seen. Load-store or store-store: its later writes carry it. (Its own writes in its
     * floor change nothing: it reads its own locations coherently already.)
     */
    private void barrier(ThreadState s, Mapping.Barrier b) {
        if (b == Mapping.Barrier.NONE) {
            return;
        }
        if (b.storeLoad) {
            dmb(s); // A store-load fence alone (RISC-V's fence w,r) is rounded up: on the strong side.
            return;
        }
        if (b.loadLoad || b.loadStore) {
            s.floor = View.join(s.floor, s.observed);
        }
        if (b.cumulative && (b.loadStore || b.storeStore)) {
            dmbSt(s); // Not after an isync: its later writes don't carry what it saw.
        }
        if (b.loadStore) {
            s.barriers++; // Its later writes are after its earlier reads: what keeps a promise.
            s.derives.fence();
        }
    }

    /** For every run: a search compares one run's ops with the next's. */
    private static final Object BARRIERS =
            new nz.rd.determino.internal.engine.Op.Ordering("the order of full barriers");

    @Override
    public Object barrierOrder(Accessing what, Jmm.Mode mode) {
        boolean full =
                switch (what) {
                    case LOAD -> mapping.load(mode).before().storeLoad
                            || mapping.load(mode).after().storeLoad;
                    case STORE -> mapping.store(mode).before().storeLoad
                            || mapping.store(mode).after().storeLoad;
                    case READ_MODIFY_WRITE -> mapping.rmw(mode).before().storeLoad
                            || mapping.rmw(mode).after().storeLoad;
                    case MONITOR -> mapping.monitorEnter().storeLoad || mapping.monitorExit().storeLoad;
                };
        return full ? BARRIERS : null;
    }

    @Override
    public boolean splitsBarrierBefore(Jmm.Mode mode, boolean store) {
        return (store ? mapping.store(mode) : mapping.load(mode)).before().storeLoad;
    }

    @Override
    public void barrierBefore(Ctx ctx, Jmm.Mode mode, boolean store) {
        ThreadState s = state(ctx);
        barrier(s, (store ? mapping.store(mode) : mapping.load(mode)).before());
        s.beforeTaken = true;
    }

    /** An access's leading barrier, unless its own step has just been taken ({@link #barrierBefore}). */
    private void before(ThreadState s, Mapping.Access access) {
        if (s.beforeTaken) {
            s.beforeTaken = false;
        } else {
            barrier(s, access.before());
        }
    }

    /** A full barrier takes what other threads' full ones saw, and gives them what it saw ({@link #dmb}). */
    @Override
    public boolean fenceReachesOthers(Fence fence) {
        return mapping.fence(fence).storeLoad;
    }

    @Override
    public void fence(Ctx ctx, Fence fence) {
        barrier(state(ctx), mapping.fence(fence));
    }

    @Override
    public void freeze(Ctx ctx, Object o, String declaringClass, boolean initialising) {
        barrier(state(ctx), mapping.constructorEnd());
    }

    @Override
    public void volatileConstructorEnd(Ctx ctx) {
        if (mapping.constructorEndAfterVolatile()) {
            barrier(state(ctx), mapping.constructorEnd());
        }
    }

    @Override
    public void release(Ctx ctx, Object sync) {
        ThreadState s = state(ctx);
        barrier(s, mapping.monitorExit());
        syncs.merge(sync, s.observed, View::join);
        syncBounds.merge(sync, s.coSeen, View::join);
        if (s.derives.all() != 0) {
            syncPromises.merge(sync, s.derives.all(), (a, b) -> a | b);
        }
    }

    @Override
    public void acquire(Ctx ctx, Object sync) {
        receive(state(ctx), syncs.get(sync), syncBounds.get(sync));
        Long promises = syncPromises.get(sync);
        if (promises != null) {
            state(ctx).derives.raise(promises);
        }
    }

    /** The load's barriers: a full one before it on POWER, and after it on ARMv7. What changes the state has one too. */
    @Override
    public void looked(Ctx ctx, Object state) {
        ThreadState s = state(ctx);
        barrier(s, mapping.load(Jmm.Mode.VOLATILE).before());
        barrier(s, mapping.load(Jmm.Mode.VOLATILE).after());
    }

    @Override
    public void monitorEntered(Ctx ctx) {
        ThreadState s = state(ctx);
        barrier(s, mapping.monitorEnter());
        s.floor = View.join(s.floor, s.updated); // POWER: its load-and-reserve comes after theirs, and an isync follows.
    }

    @Override
    public void started(Ctx parent, Ctx child) {
        ThreadState p = state(parent);
        dmb(p);
        receive(state(child), p.observed, p.coSeen);
        state(child).derives.raise(p.derives.all());
    }

    /** The joiner sees what the ended thread saw. (Its exit's own barriers aren't modelled: they happened when it ended.) */
    @Override
    public void joined(Ctx joiner, Ctx ended) {
        receive(state(joiner), state(ended).observed, state(ended).coSeen);
        state(joiner).derives.raise(state(ended).derives.all());
    }

    // ---- reads ----

    @Override
    public void readUnseen(Ctx ctx, Object o, String[] fields) {
        ThreadState s = state(ctx);
        View dependency = o == null ? null : s.tracker.dependency(o, null, -1);
        for (History h :
                Model.named(o == null ? statics : histories.get(o), fields).values()) {
            Write seen = h.writes.get(h.written());
            h.staleStreak.remove(s.index);
            readMade(s, h, seen);
            dependent(early(s, o, null, -1), h, seen);
            if (AddressDependencies.carries(seen.value())) {
                s.floor = View.join(s.floor, View.join(seen.carries(), dependency));
            }
        }
    }

    @Override
    public void readByTheJvm(Ctx ctx, Object o, String field) {
        ThreadState s = state(ctx);
        for (History h :
                Model.named(o == null ? statics : histories.get(o), new String[] {field}).values()) {
            Write seen = h.writes.get(h.written());
            h.staleStreak.remove(s.index);
            readMade(s, h, seen);
            dependent(early(s, o, null, -1), h, seen);
        }
    }

    /** The thread reads the latest write made at {@code h}, whatever it might have read there: no load site, no choice. */
    private void readMade(ThreadState s, History h, Write seen) {
        if (h.promises > 0 && floor(s, h, null) > seen.seq()) {
            brokenPromise = true; // It reads what has been made, behind what its thread has read.
        }
        s.coh.merge(h, seen.seq(), Math::max);
        s.observed = View.join(s.observed.with(h, seen.seq()), seen.carries());
        s.coSeen = View.join(s.coSeen, seen.coBound());
        s.derives.loaded(-1, seen.derives());
        s.carriedByDeps.loaded(-1, seen.carries());
    }

    @Override
    public void handOver(Ctx ctx, Sites.HandOver call) {
        ThreadState s = state(ctx);
        s.tracker.handOver(call);
        if (promisesMade > 0) {
            s.early.handOver(call);
        }
    }

    @Override
    public void parameter(Ctx ctx, Object value, Sites.Parameter parameter) {
        ThreadState s = state(ctx);
        s.tracker.parameter(value, parameter);
        if (promisesMade > 0) {
            s.early.parameter(value, parameter);
        }
    }

    /** The promises that the address of a read through {@code o} came of, as bits. */
    private long early(ThreadState s, Object o, int[] sources, int site) {
        Long promises = promisesMade == 0 || o == null ? null : s.early.dependency(o, sources, site);
        return promises == null ? 0 : promiseOrder.closure(promises);
    }

    /** A read whose address came of {@code promises} returned {@code seen}. */
    private void dependent(long promises, History h, Write seen) {
        for (long rest = promises; rest != 0; rest &= rest - 1) {
            promisesRead.get(Long.numberOfTrailingZeros(rest)).dependent.add(new Returned(h, seen.seq()));
        }
    }

    @Override
    public void spanning(Ctx ctx, Object array, String[] elements, Object[] values, int site) {
        long promises = early(state(ctx), array, null, site);
        for (int i = 0; promises != 0 && i < elements.length; i++) {
            History h = history(array, elements[i], values[i]);
            dependent(promises, h, h.writes.get(h.written()));
        }
    }

    /** The oldest write at {@code h} a read by {@code s} may return, given what the read is ordered after. */
    private long floor(ThreadState s, History h, View dependency) {
        long f = Math.max(s.coh.getOrDefault(h, -1L), s.floor.get(h));
        return dependency == null ? f : Math.max(f, dependency.get(h));
    }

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
        ThreadState s = state(ctx);
        Mapping.Access access = mapping.load(mode);
        if (!initialising) {
            before(s, access); // POWER: sync before a volatile load.
        }
        Object[] promise = s.promise;
        s.promise = null;
        History h = history(o, field, actual);
        List<Write> w = h.writes;
        View dependency = o == null ? null : s.tracker.dependency(o, sources, site);
        if (dependency != null) {
            s.carriedByDeps.raise(dependency); // A load that might fault orders the writes after it.
        }
        long early = early(s, o, sources, site);
        for (long rest = early; rest != 0; rest &= rest - 1) { // Kept since: after what the write that kept it carried.
            dependency = View.join(dependency, promisesRead.get(Long.numberOfTrailingZeros(rest)).carries);
        }
        int end = h.written();
        int pick = end;
        if (promise != null) {
            pick = -1;
            for (int i = 0; i < w.size(); i++) {
                if (w.get(i).thread() == PROMISED && Atomics.same(w.get(i).value(), promise[0])) {
                    pick = i;
                }
            }
            if (pick < 0) {
                Promise p = new Promise(promisesMade++);
                promisesRead.add(p);
                w.add(new Write(promise[0], PROMISED, h.next(), View.NONE, 0, p, boundBefore(h, w.size())));
                h.promises++;
                promisesOpen++;
                pick = w.size() - 1;
            }
        } else if (!initialising) {
            // The latest write made is the usual; any other it isn't bound past, a promise another thread has read
            // included, is a departure. A write the model didn't see binds everyone.
            long floor = floor(s, h, dependency);
            List<Integer> may = new ArrayList<>();
            for (int i = w.size() - 1; i >= 0 && may.size() <= depth; i--) {
                Write x = w.get(i);
                if (x.seq() < floor) {
                    break;
                }
                if (i == end) {
                    may.add(0, i);
                } else {
                    may.add(i);
                }
                if (x.thread() == EVERYONE) {
                    break;
                }
            }
            if (may.isEmpty()) {
                may.add(end);
            }
            if (h.staleStreak.getOrDefault(s.index, 0) >= Jmm.EVENTUAL_VISIBILITY) {
                may = may.subList(0, 1);
            }
            pick = may.get(0);
            if (may.size() > 1) {
                List<String> values = new ArrayList<>();
                for (int i : may) {
                    Object v = w.get(i).value();
                    values.add(String.valueOf(
                                    v == null || !AddressDependencies.carries(v)
                                            ? v
                                            : v.getClass().getSimpleName())
                            + (w.get(i).thread() == PROMISED ? ", not written yet" : ""));
                }
                pick = may.get(ctx.choose("read of " + describe, values, 0.3));
            }
        }
        Write seen = w.get(pick);
        if (pick < end) {
            h.staleStreak.merge(s.index, 1, Integer::sum);
        } else {
            h.staleStreak.remove(s.index);
        }
        long derives = seen.derives();
        s.coh.merge(h, seen.seq(), Math::max);
        if (seen.thread() == PROMISED) {
            derives |= seen.promise().bit;
            seen.promise().readers.add(new int[] {s.index, s.barriers});
            s.observed = s.observed.with(h, seen.seq()); // What it carries is known once it is written: keep().
        } else {
            s.observed = View.join(s.observed.with(h, seen.seq()), seen.carries());
        }
        s.coSeen = View.join(s.coSeen, seen.coBound());
        dependent(early, h, seen);
        if (promisesMade > 0) {
            s.early.loaded(seen.value(), site, early | (seen.thread() == PROMISED ? seen.promise().bit : 0));
        }
        s.derives.loaded(site, derives);
        s.carriedByDeps.loaded(site, seen.carries());
        if (access.after().loadStore) { // An acquiring load: every later write is after it, whatever comes of its value.
            s.carriedByDeps.raise(seen.carries());
        }
        s.tracker.loaded(seen.value(), site, View.join(seen.carries(), dependency));
        barrier(s, access.after()); // ARMv7: LDR; DMB. POWER: ld; twi; isync.
        return seen.value();
    }

    // ---- writes ----

    @Override
    public Object write(
            Ctx ctx, Object o, String field, Object old, Object value, Jmm.Mode mode, boolean initialising, int site) {
        return write(ctx, o, field, old, value, mode, initialising, site, false);
    }

    private Object write(
            Ctx ctx,
            Object o,
            String field,
            Object old,
            Object value,
            Jmm.Mode mode,
            boolean initialising,
            int site,
            boolean exclusive) {
        ThreadState s = state(ctx);
        History h = history(o, field, old);
        h.real = value;
        if (initialising) {
            h.writes.add(new Write(
                    value, EVERYONE, h.next(), View.NONE, 0, null)); // The class's initialisation lock publishes it.
            return value;
        }
        Mapping.Access access = mapping.store(mode);
        before(s, access); // ARMv7: DMB; STR. POWER: lwsync; st.
        View carries = View.join(s.release, s.carriedByDeps.before(site));
        long derives = s.derives.before(site);
        derived(derives);
        View coBound = View.join(carries, s.coRelease);
        for (long rest = promiseOrder.closure(derives); rest != 0; rest &= rest - 1) {
            // After a promise that has been kept since it was read: after what the write that kept it was after too.
            Promise p = promisesRead.get(Long.numberOfTrailingZeros(rest));
            carries = View.join(carries, p.carries);
            coBound = View.join(coBound, p.coBound);
        }
        View bound = View.join(coBound, s.received), bringing = carries;
        Write last = h.writes.get(h.writes.size() - 1);
        if (!exclusive
                && (mode == Jmm.Mode.PLAIN || mode == Jmm.Mode.OPAQUE)
                && last.thread() == PROMISED
                && Atomics.same(last.value(), value)
                && carries.get(h) < last.seq()
                && keeps(s, h, last, derives, coBound)
                && last.promise().dependent.stream().allMatch(read -> read.seq() >= bringing.get(read.h()))) {
            follows(s, h, h.writes.size() - 1);
            h.writes.set(
                    h.writes.size() - 1,
                    new Write(value, s.index, last.seq(), carries, derives, null, View.join(bound, last.coBound())));
            last.promise().carries = carries;
            last.promise().coBound = coBound;
            promiseOrder.kept(last.promise().bit, derives);
            if (last.promise().derivedWrites) {
                derived(derives); // The writes after this promise are after those it is ordered after too.
            }
            h.promises--;
            promisesOpen--;
            for (int[] reader : last.promise().readers) {
                ThreadState r = byIndex.get(reader[0]);
                r.observed = View.join(r.observed, carries);
                r.coSeen = View.join(r.coSeen, bound);
            }
            wrote(s, h, last.seq());
        } else {
            int at = exclusive ? h.writes.size() : place(ctx, s, h, field, bound);
            if (at < h.writes.size() && !placedBefore.contains(h)) {
                placedBefore.add(h);
            }
            long seq = at == h.writes.size()
                    ? h.next()
                    : (h.writes.get(at - 1).seq() + h.writes.get(at).seq()) / 2;
            follows(s, h, at);
            h.writes.add(
                    at, new Write(value, s.index, seq, carries, derives, null, View.join(bound, boundBefore(h, at))));
            if (exclusive) {
                h.lastExclusive = seq;
            }
            if (h.writes.size() > 2 * depth) {
                h.writes.subList(0, h.writes.size() - depth).clear();
            }
            wrote(s, h, seq);
        }
        barrier(s, access.after()); // ARMv7, volatile: STR; DMB. POWER: nothing.
        // Placed before later writes, it isn't what memory is to hold: the last write made still is.
        h.real = h.writes.get(h.written()).value();
        return h.real;
    }

    /** What a write at {@code at} goes after by propagation because the one before it did: its own readers are told too. */
    private static View boundBefore(History h, int at) {
        return at == 0 ? View.NONE : h.writes.get(at - 1).coBound();
    }

    /**
     * The thread's write goes at {@code at}. After another thread's, its later writes, past a barrier, go after what that
     * one had to (2+2W+lwsyncs is forbidden).
     */
    private static void follows(ThreadState s, History h, int at) {
        if (at > 0 && h.writes.get(at - 1).thread() != s.index) {
            s.coSeen = View.join(s.coSeen, h.writes.get(at - 1).coBound());
        }
    }

    /** A write is made that is ordered after {@code promises}: what keeps one mustn't carry anything, or this write would have to be after it. */
    private void derived(long promises) {
        long all = promiseOrder.closure(promises);
        if (all != 0) {
            for (Promise p : promisesRead) {
                p.derivedWrites |= (all & p.bit) != 0;
            }
        }
    }

    private static void wrote(ThreadState s, History h, long seq) {
        s.coh.merge(h, seq, Math::max);
        s.observed = s.observed.with(h, seq);
    }

    /**
     * Whether a write may be the one a promise's readers read: it isn't ordered after the promise, its thread hasn't
     * been made to see the promise (it would be after it), and if it is bound by a view, no reader has passed a barrier
     * since its read, and no write deriving from the promise has been made (each would have had to come after that
     * view: B-cumulativity).
     */
    private boolean keeps(ThreadState s, History h, Write promise, long derives, View coBound) {
        if ((promiseOrder.closure(derives) & promise.promise().bit) != 0 || floor(s, h, null) >= promise.seq()) {
            return false;
        }
        for (int[] reader : promise.promise().readers) {
            if (reader[0] == s.index) {
                return false;
            }
            if (!coBound.isEmpty() && byIndex.get(reader[0]).barriers > reader[1]) {
                return false;
            }
        }
        return coBound.isEmpty() || !promise.promise().derivedWrites;
    }

    /**
     * The latest write at {@code h} that a write bound by {@code coBound} goes after by propagation: what it is bound by
     * itself, and what each write coherence puts before one of those is. A write placed after others took their bounds
     * with it ({@code coSeen}); one placed <em>before</em> others gives them bounds they were made without, which are
     * followed here. (T1: y = 1; fence; x = 1. T2: x = 2; fence; y = 2, placed before T1's: x = 1 now goes after x = 2.)
     */
    private long boundAt(History h, View coBound) {
        View bound = coBound;
        for (boolean more = !placedBefore.isEmpty(); more; ) {
            View before = bound;
            for (History l : placedBefore) {
                long to = bound.get(l);
                for (Write x : l.writes) {
                    if (x.seq() > to) {
                        break;
                    }
                    bound = View.join(bound, x.coBound());
                }
            }
            more = bound != before && !bound.same(before, placedBefore);
        }
        return bound.get(h);
    }

    /**
     * Where a plain write goes in its location's coherence order: last (the usual), or before some of the latest
     * writes by other threads that it isn't bound to come after (its thread hasn't read, made, or been made to see
     * them, and it needn't go after them by propagation: {@link #boundAt}), not before a read-modify-write's, an initial or a promised
     * one (2+2W, a departure).
     */
    private int place(Ctx ctx, ThreadState s, History h, String field, View coBound) {
        List<Write> w = h.writes;
        long bound = Math.max(h.lastExclusive, floor(s, h, null));
        if (w.get(w.size() - 1).seq() > bound && w.get(w.size() - 1).thread() != s.index) {
            bound = Math.max(bound, boundAt(h, coBound));
        }
        int n = 0;
        for (int i = w.size() - 1; i >= 1 && n < depth; i--, n++) {
            Write x = w.get(i);
            if (x.thread() < 0
                    || x.thread() == s.index
                    || x.seq() <= bound
                    || x.seq() - w.get(i - 1).seq() < 2) {
                break;
            }
        }
        if (n == 0) {
            return w.size();
        }
        List<String> options = new ArrayList<>();
        options.add("last");
        for (int i = 1; i <= n; i++) {
            options.add("before " + i + " later write(s)");
        }
        return w.size() - ctx.choose("coherence order of the write to " + field, options, 0.3);
    }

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
        ThreadState s = state(ctx);
        History h = history(o, field, before);
        Mapping.Rmw rmw = mapping.rmw(mode);
        if (!initialising) {
            barrier(s, rmw.before());
        }
        // LDREX: the latest write; STREX: right after it.
        Write seen = h.writes.get(h.written());
        if (!initialising) {
            readMade(s, h, seen);
            if (mapping.updatesReadInOrder()) { // The next one's read needs no telling: it is of the latest write.
                s.updated = View.join(s.updated.with(h, seen.seq()), seen.carries());
            }
            if (!wrote) { // What its address came of isn't known here. A write of its own is after every load anyway.
                dependent(promiseOrder.closure(s.derives.all()), h, seen);
            }
            s.tracker.loaded(seen.value(), site, seen.carries()); // An index, or a reference to read through.
        }
        if (wrote) {
            write(ctx, o, field, before, after, Jmm.Mode.PLAIN, initialising, -1, true);
        }
        if (!initialising) {
            barrier(s, rmw.after());
        }
        return after;
    }

    // ---- load buffering ----

    @Override
    public boolean promises(Ctx ctx, Object o, String field, Jmm.Mode mode, String describe) {
        if (!loadBuffering || mode != Jmm.Mode.PLAIN && mode != Jmm.Mode.OPAQUE) {
            return false;
        }
        Map<String, History> byField = o == null ? statics : histories.get(o);
        History h = byField == null ? null : byField.get(field);
        List<Object> constants = sites.constants(field, loaded);
        if (constants.isEmpty() || promisesMade >= Promises.MAX) {
            return false;
        }
        List<Object> promisable = new ArrayList<>(constants);
        if (h != null && h.promises > 0) {
            for (Write w : h.writes) {
                if (w.thread() == PROMISED) {
                    promisable.removeIf(c -> Atomics.same(c, w.value()));
                }
            }
        }
        if (promisable.isEmpty()) {
            return false;
        }
        int chosen = Promises.choose(ctx, describe, promisable, promisesOffered++);
        state(ctx).promise = chosen == 0 ? null : new Object[] {promisable.get(chosen - 1)};
        return chosen != 0;
    }
}

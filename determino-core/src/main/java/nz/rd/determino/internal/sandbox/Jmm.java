package nz.rd.determino.internal.sandbox;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.scope.Scoped;

/**
 * The Java memory model: every location a history of
 * writes, every thread a vector clock of what it has synchronised with; a plain read may return any write the
 * reader hasn't been forced past, the latest being the usual and a staler one a departure. Volatile accesses are
 * sequentially consistent (a volatile read never passes over a volatile write, though it may a plain one it isn't
 * forced past); a release write carries its writer's clock and an acquire read that sees it joins it;
 * monitors, starts and joins add the other edges. Dependency ordering (reads through a reference see at least what
 * the write that published it had seen) comes from an {@link AddressDependencies} over vector clocks: everywhere if
 * asked for, else only for reads of the fields and elements of surrogate JDK classes, whose code was written for the
 * JVMs that give it ({@code ConcurrentSkipListMap}: "linked objects are transitively acquired via dependent reads").
 *
 * <p>Real memory holds the latest write made; the model decides what a read returns, and where a write goes in its
 * location's coherence order: last, or (a departure) before a few of the latest writes by threads it doesn't happen
 * after, so that two threads' stores to two locations can each end up overwritten by the other's earlier one (2+2W).
 *
 * <p>The specification's own causality rules (17.4.8) are known to be broken (Sevcik and Aspinall, "On Validity of Program
 * Transformations in the Java Memory Model", ECOOP 2008). As jcstress does, this takes the model to be happens-before
 * consistency with no values out of thin air. By its letter, a read through a reference isn't ordered after the read
 * that gave it: every CPU orders them, but a compiler that guessed values might not, and the letter is what is promised.
 *
 * <p>Final fields follow JLS 17.5: at the end of a constructor the final fields its class declares freeze, and a
 * write of the reference after that, a plain one included, publishes them; a read of a final through a reference
 * so published is forced up to the freeze, as is everything reachable from it (17.5.1). A reference that escaped
 * before the freeze guarantees nothing; one whose origin the model didn't see is taken as published.
 *
 * <p>Load buffering, if the scenario asks for it: a plain read of a field may return a constant that some store in
 * a class the run has loaded writes to it and that hasn't been written (a <em>promise</em>, a write in the location's
 * history that nobody has made yet). It is kept by a later plain store of that value there by another thread, if
 * that store doesn't happen after any read of the promise (by the clocks) and isn't ordered after one: each write
 * carries the promises it is ordered after, through what {@link WriteDependencies} says it depends on, its thread's
 * fences, releases and acquires, and the writes its thread read; and a promise is ordered after whatever the write that
 * kept it was. So no value justifies itself, alone or by way of another promise (17.4.8's causality, on the strong
 * side), and a load a fence keeps before a store isn't satisfied by what follows from that store. A run that ends
 * with a promise not kept is discarded.
 *
 * <p>The model prunes nothing.
 */
final class Jmm implements Model {
    /**
     * An access's mode. {@code OPAQUE} ({@code getOpaque}/{@code setOpaque}) orders no more than {@code PLAIN} but is
     * coherent (a thread's opaque reads of a location never go backwards, even with incoherent plain reads) and makes
     * progress (no compiler hoists it out of a loop).
     */
    enum Mode {
        PLAIN,
        OPAQUE,
        ACQUIRE,
        RELEASE,
        VOLATILE
    }

    /** How many reads in a row a thread may make of a location, each stale, before its latest write has arrived. */
    static final int EVENTUAL_VISIBILITY = 16;
    /** How many of a location's latest writes a read may go back over, by default ({@code Sandbox.historyDepth}). */
    static final int MAX_STALENESS = 32;

    private static final int EVERYONE = -1;
    /** The writer of a promise nobody has kept yet. */
    private static final int PROMISED = -2;

    /** The gap between consecutive writes' {@code seq}s at a location. */
    private static final long STRIDE = 1L << 20;

    /**
     * A value read before it was written: who has read it while it wasn't (thread index, that thread's epoch at the
     * read, how many acquire fences it had passed by then).
     */
    private static final class Promise {
        final long bit;
        final List<int[]> readers = new ArrayList<>();

        Promise(int id) {
            bit = 1L << id;
        }
    }

    static final class Clock {
        int[] c = new int[4];

        int get(int i) {
            return i < c.length ? c[i] : 0;
        }

        int tick(int i) {
            if (i >= c.length) {
                c = Arrays.copyOf(c, Math.max(i + 1, c.length * 2));
            }
            return ++c[i];
        }

        Clock join(Clock o) {
            if (c.length < o.c.length) {
                c = Arrays.copyOf(c, o.c.length);
            }
            for (int i = 0; i < o.c.length; i++) {
                c[i] = Math.max(c[i], o.c[i]);
            }
            return this;
        }

        boolean covers(Clock o) {
            for (int i = 0; i < o.c.length; i++) {
                if (o.c[i] > get(i)) {
                    return false;
                }
            }
            return true;
        }

        Clock copy() {
            Clock k = new Clock();
            k.c = c.clone();
            return k;
        }

        static Clock joined(Clock a, Clock b) {
            return a.copy().join(b);
        }
    }

    /**
     * @param publisher the writer's clock, if the value written is an object whose final fields had frozen (else null)
     * @param derives the promises this write is ordered after ({@link #keeps}), as bits
     * @param promise for a promise not yet kept ({@code thread} is PROMISED), its record
     * @param carried for a reference written, if reads through it are dependency-ordered: what the writer's reads through
     *     it were ordered after, as its loads of the reference left them (null: nothing). A read through it, by way of
     *     this write, sees at least that too: the reference's data dependency, passed on (data;rf)
     */
    private record Write(
            Object value,
            int thread,
            int epoch,
            long seq,
            Clock release,
            Clock publisher,
            long derives,
            Promise promise,
            Clock carried) {
        Write(Object value, int thread, int epoch, long seq, Clock release, Clock publisher) {
            this(value, thread, epoch, seq, release, publisher, 0, null, null);
        }

        Write(
                Object value,
                int thread,
                int epoch,
                long seq,
                Clock release,
                Clock publisher,
                long derives,
                Promise promise) {
            this(value, thread, epoch, seq, release, publisher, derives, promise, null);
        }
    }

    private static final class History {
        final List<Write> writes = new ArrayList<>();
        /** Per thread, the latest write it has read here, whatever it has read since: no opaque or stronger read of its goes behind that. */
        final Map<Integer, Long> lastRead = new HashMap<>();

        final Map<Integer, Integer> staleStreak = new HashMap<>();
        /** Spaced {@link #STRIDE} apart, so that a write placed before later ones (2+2W) has a {@code seq} between its neighbours'. */
        long nextSeq;
        /** What real memory held after the last write here the model saw. */
        Object real;

        boolean seen;
        int promises;
        /** The {@code seq} of the last volatile write here: no volatile read returns an older one. */
        long lastVolatile = -1;
        /**
         * What every volatile write here so far has released, and the promises they are ordered after; null with none. One
         * synchronises with each volatile read after it in the synchronisation order (17.4.4), also one that
         * returns a later write.
         */
        Clock volatileReleases;

        long volatileDerives;
        /** The {@code seq} of the last read-modify-write's write here: nothing goes between it and the write it read. */
        long lastExclusive = -1;
        /** The {@code seq} of the last write here that the model didn't see, by the JDK's code ({@link #sync}); -1: none. */
        long lastUnseen = -1;

        long next() {
            return nextSeq += STRIDE;
        }

        /** The latest write that has been made. */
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
        final Clock clock;
        final AddressDependencies<Clock> tracker;
        /** Per object with finals, what the writes this thread got its reference from published of its freezes. */
        final WeakIdentityMap<Clock> finalViews = new WeakIdentityMap<>();
        /** Per object, the freeze its whole state is at least as new as (17.5.1's transitive guarantee). */
        final WeakIdentityMap<Clock> deepViews = new WeakIdentityMap<>();
        /** After a release fence: what later plain writes publish (C11's fence semantics). */
        Clock fenceRelease;
        /** What the plain reads since the last acquire fence saw released: an acquire fence takes it. */
        final Clock seenReleases = new Clock();
        /** Per location, the latest write (by {@code seq}) this thread has read or made: what its full fences pass on. */
        final Map<History, Long> observed = new IdentityHashMap<>();
        /** The locations whose {@link #observed} entry has risen since its last full fence: only theirs have more to pass on. */
        final java.util.Set<History> observedRisen = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        /** Per location, the oldest write its reads may still return, from the full fences and volatiles before its last full fence. */
        final Map<History, Long> floor = new IdentityHashMap<>();
        /** How much of {@link Jmm#floorsRaised} is in {@link #floor}, from the run's start: none yet. */
        long floorsTaken = -1;
        /** Per object, what this thread's last read at each site returned; and which of those reads are hoisted. */
        final WeakIdentityMap<Copies> copies = new WeakIdentityMap<>();
        /** The promises each of its writes derives from. */
        final WriteDependencies<Long> deps;
        /** The value its next read is to be promised, chosen before that step; null for none. */
        Object[] promise;
        /** The write its read-modify-write is to read, chosen in that step ({@link Jmm#toUpdate}); null: the latest made. */
        Write update;
        /** How many acquire, load-load and full fences it has passed: what its plain reads saw released is taken at each. */
        int acquireFences;
        /**
         * Coherence of plain reads: per location, what binds every read of it (what was read before the thread's last
         * compiler barrier, and by its opaque and stronger reads); and per receiver path (the load sites that gave the
         * reference), what plain reads through that path have read since. A compiler may run two plain loads of one
         * field through references it can't prove the same in either order (HotSpot's C2: jcstress
         * {@code BasicJMM_05_Coherence.SameRead}), so coherence binds them only through one path.
         */
        final Map<History, Long> cohAll = new IdentityHashMap<>();
        /**
         * The locations whose {@link #cohAll} entry has risen since the last compiler barrier: only theirs can raise
         * {@link #cohBound} there (both only rise), so a barrier costs what was read since, not all ever read.
         */
        final java.util.Set<History> cohRisen = java.util.Collections.newSetFromMap(new IdentityHashMap<>());

        final Map<History, Long> cohBound = new IdentityHashMap<>();
        final Map<History, Map<Path, Long>> cohByPath = new IdentityHashMap<>();

        /** With incoherent plain reads: per location, the latest write read since the last fence that keeps reads in order. */
        final Map<History, Long> readSinceFence = new IdentityHashMap<>();

        ThreadState(int index, Clock clock, Sites sites) {
            this.index = index;
            this.clock = clock;
            this.tracker = new AddressDependencies<>(sites, new Clock(), Clock::joined);
            this.deps = new WriteDependencies<>(sites, 0L, (a, b) -> a | b);
        }
    }

    /** Whether reads through any reference are dependency-ordered; if not, only those through a surrogate JDK object's. */
    private final boolean dependencyOrdering;

    private final Map<String, ThreadState> threads = new HashMap<>();
    private final WeakIdentityMap<Map<String, History>> histories = new WeakIdentityMap<>();
    private final Map<String, History> statics = new HashMap<>();
    private final WeakIdentityMap<Clock> syncs = new WeakIdentityMap<>();
    /** Per object, per class of its whose constructor has ended, the clock at that freeze. */
    private final WeakIdentityMap<Map<String, Clock>> freezes = new WeakIdentityMap<>();
    /** A view meaning "published by a write the model didn't see": it covers every freeze. */
    private static final Clock PUBLISHED = new Clock();

    /**
     * Whether plain reads of one location by one thread never go backwards. The JMM's letter doesn't promise it
     * (only volatile, opaque and acquire accesses are coherent, and opaque reads here always are), though most of
     * the time every JVM gives it.
     */
    private final boolean coherentPlainReads;

    /**
     * Whether a compiler may hoist a plain read out of a loop: a thread's read at a site it has read at before may
     * keep the value it got there last time, and then always does, whatever is written (the value is in a register).
     */
    private final boolean hoisting;
    /** With {@link #hoisting} on: whether the read at a load site may be hoisted ({@code Sandbox.hoistedReads(scope)}: its code's class). */
    private final java.util.function.IntPredicate hoistingAt;

    private final Sites sites;
    /** Whether this run has loaded a class (by binary name): only the constants its stores write are promised. */
    private final java.util.function.Predicate<String> loaded;

    private final boolean loadBuffering;
    /**
     * How many of a location's latest writes a read may go back over, and a write be placed before (2+2W): each one a
     * choice at every such access ({@code Sandbox.historyDepth}). Only writes the thread hasn't seen and doesn't happen
     * after are passed, and those are few but in a program whose threads race on one location.
     */
    private final int depth;
    /** The run's own settings per scope ({@code Sandbox.dependencyOrdering}), over the JDK's ({@link #JDK_OWNED}). */
    private final nz.rd.determino.internal.scope.ScopeTable scopes;

    private final Map<Class<?>, Boolean> scopedOrdering = new HashMap<>();
    private final Promises.Order promiseOrder = new Promises.Order();
    /** The promises each lock, thread start and so on was released after, as bits; none where absent. */
    private final WeakIdentityMap<Long> syncPromises = new WeakIdentityMap<>();

    private int promisesMade;
    private int promisesOpen;
    /** How many reads were offered one ({@link Promises#chance}). */
    private int promisesOffered;
    /** A read came back behind a promise its thread had read: the run is no execution, whoever keeps the promise. */
    private boolean brokenPromise;

    Jmm(
            boolean dependencyOrdering,
            boolean coherentPlainReads,
            boolean hoisting,
            java.util.function.IntPredicate hoistingAt,
            Sites sites,
            java.util.function.Predicate<String> loaded,
            boolean loadBuffering,
            int depth,
            nz.rd.determino.internal.scope.ScopeTable scopes) {
        this.depth = depth;
        this.scopes = scopes;
        this.dependencyOrdering = dependencyOrdering;
        this.coherentPlainReads = coherentPlainReads;
        this.hoisting = hoisting;
        this.hoistingAt = hoistingAt;
        this.sites = sites;
        this.loaded = loaded;
        this.loadBuffering = loadBuffering;
    }

    @Override
    public boolean promiseBroken() {
        return brokenPromise || promisesOpen > 0;
    }

    /** Whether the thread has read a write at {@code h} later than every one made there. */
    private static boolean readAhead(ThreadState s, History h) {
        Long last = h.promises == 0 ? null : s.cohAll.get(h);
        return last != null && last > h.writes.get(h.written()).seq();
    }

    private ThreadState state(Ctx ctx) {
        ThreadState known = threads.get(ctx.id()); // Nearly always: with no lambda made to look.
        return known != null
                ? known
                : threads.computeIfAbsent(ctx.id(), id -> new ThreadState(threads.size(), new Clock(), sites));
    }

    /** {@code Thread.start}: everything the parent has done happens before the child. */
    @Override
    public void started(Ctx parent, Ctx child) {
        ThreadState p = state(parent);
        ThreadState c = new ThreadState(threads.size(), p.clock.copy(), sites);
        c.deps.raise(p.deps.all());
        threads.put(child.id(), c);
        p.clock.tick(p.index);
    }

    /** A join that returned, or an {@code isAlive} that said no: the thread's end is seen. */
    @Override
    public void joined(Ctx joiner, Ctx ended) {
        state(joiner).clock.join(state(ended).clock);
        state(joiner).deps.raise(state(ended).deps.all());
        compilerBarrier(joiner);
    }

    /** Leaving a monitor, or anything else that publishes through {@code sync}. */
    @Override
    public void release(Ctx ctx, Object sync) {
        ThreadState s = state(ctx);
        s.clock.tick(s.index);
        syncs.computeIfAbsent(sync, Clock::new).join(s.clock);
        if (s.deps.all() != 0) {
            syncPromises.merge(sync, s.deps.all(), (a, b) -> a | b);
        }
    }

    @Override
    public void acquire(Ctx ctx, Object sync) {
        Clock c = syncs.get(sync);
        if (c != null) {
            state(ctx).clock.join(c);
        }
        Long promises = syncPromises.get(sync);
        if (promises != null) {
            state(ctx).deps.raise(promises);
        }
        compilerBarrier(ctx);
    }

    /**
     * Hoisted reads end where the compiler has to read again: an acquire, a fence, a call it can't see into. Plain
     * loads through different references aren't moved across it either: what was read before binds every read after.
     */
    @Override
    public void compilerBarrier(Ctx ctx) {
        ThreadState s = state(ctx);
        if (hoisting) {
            s.copies.clear();
        }
        for (History h : s.cohRisen) {
            s.cohBound.merge(h, s.cohAll.get(h), Math::max);
        }
        s.cohRisen.clear();
        s.cohByPath.clear();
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
        syncPromises.clear();
        freezes.clear(); // Whoever has a reference to an object sees it whole.
        unseenRelease.clear();
        fenceFloors.clear();
        floorsForgotten += floorsRaised.size();
        floorsRaised.clear();
        for (ThreadState s : threads.values()) {
            s.finalViews.clear();
            s.deepViews.clear();
            s.observed.clear();
            s.observedRisen.clear();
            s.floor.clear();
            s.cohAll.clear();
            s.cohRisen.clear();
            s.cohBound.clear();
            s.cohByPath.clear();
            s.readSinceFence.clear();
            s.tracker.forget();
            for (Object o : s.copies.keys()) {
                if (!s.copies.get(o).keepHoisted()) {
                    s.copies.remove(o);
                }
            }
        }
    }

    private History history(Object o, String field) {
        return o == null
                ? statics.computeIfAbsent(field, k -> new History())
                : histories.computeIfAbsent(o, HashMap::new).computeIfAbsent(field, k -> new History());
    }

    /** By array that the JDK's code writes: what the plain stores of the threads that called it release ({@link #writesUnseen}). */
    private final WeakIdentityMap<Clock> unseenRelease = new WeakIdentityMap<>();

    @Override
    public void writesUnseen(Ctx ctx, Object array, Map<String, Object> elements) {
        elements.forEach((element, value) -> sync(array, history(array, element), value));
        Clock release = state(ctx).fenceRelease;
        if (release != null) {
            unseenRelease.merge(array, release.copy(), Clock::joined);
        }
    }

    /** A write the model didn't see (unrewritten code, an initial value) is in memory, visible to everyone. */
    private void sync(Object o, History h, Object actual) {
        if (!h.seen || !Atomics.same(h.real, actual)) {
            long seq = h.next();
            h.writes.add(new Write(actual, EVERYONE, 0, seq, h.seen ? unseenRelease.get(o) : null, null));
            h.real = actual;
            if (h.seen) {
                h.lastUnseen = seq;
            }
            h.seen = true;
        }
    }

    /**
     * What {@code ctx} reads: {@code actual} is what memory holds.
     *
     * @param sources the load sites that produced {@code o}, for dependency ordering (null: unknown)
     * @param site this load's own site
     */
    @Override
    public Object read(
            Ctx ctx,
            Object o,
            String field,
            Object actual,
            Mode mode,
            int site,
            int[] sources,
            boolean initialising,
            String describe,
            String finalOf) {
        return see(ctx, o, field, actual, mode, site, sources, initialising, describe, finalOf, false)
                .value();
    }

    /** The write a read sees; {@code latest}: the latest made, whatever the mode, or the one chosen before (a read-modify-write's read). */
    @Override
    public void readUnseen(Ctx ctx, Object o, String[] fields) {
        ThreadState s = state(ctx);
        Clock dependency = o != null && ordersDependencies(o) ? s.tracker.dependency(o, null, -1) : null;
        for (Map.Entry<String, History> e :
                Model.named(o == null ? statics : histories.get(o), fields).entrySet()) {
            String field = e.getKey();
            String finalOf = freezes.containsKey(o) ? finalOf(o.getClass(), field) : null;
            Write seen = see(ctx, o, field, e.getValue().real, Mode.OPAQUE, -1, null, false, field, finalOf, true);
            if (AddressDependencies.carries(seen.value()) && ordersDependencies(seen.value())) {
                Clock published = joined(joined(seen.release(), seen.carried()), dependency);
                if (published != null) {
                    s.clock.join(published);
                }
            }
        }
    }

    /** The class that declares {@code field} (a {@link Sites#key}) if it is a final one of {@code c}'s, else null. */
    private static String finalOf(Class<?> c, String field) {
        int dot = field.lastIndexOf('.');
        for (Class<?> k = c; k != null && dot > 0; k = k.getSuperclass()) {
            if (field.regionMatches(0, k.getName(), 0, dot) && k.getName().length() == dot) {
                try {
                    int m = k.getDeclaredField(field.substring(dot + 1)).getModifiers();
                    return java.lang.reflect.Modifier.isFinal(m) ? k.getName() : null;
                } catch (NoSuchFieldException e) {
                    return null;
                }
            }
        }
        return null;
    }

    private Write see(
            Ctx ctx,
            Object o,
            String field,
            Object actual,
            Mode mode,
            int site,
            int[] sources,
            boolean initialising,
            String describe,
            String finalOf,
            boolean latest) {
        ThreadState s = state(ctx);
        Object[] promise = s.promise;
        s.promise = null;
        if (mode != Mode.PLAIN || latest) {
            // A volatile or acquiring read: what comes after it is read again. An opaque one too: HotSpot keeps the
            // compiler from moving accesses across it.
            compilerBarrier(ctx);
        }
        History h = history(o, field);
        sync(o, h, actual);
        List<Write> w = h.writes;
        Clock dependency = o != null && ordersDependencies(o) ? s.tracker.dependency(o, sources, site) : null;
        Clock deep = o == null ? null : s.deepViews.get(o);
        Clock forced = deep;
        Clock frozen = null;
        if (finalOf != null && o != null) {
            // A final read through a reference published after the freeze is forced up to it (17.5).
            Map<String, Clock> byClass = freezes.get(o);
            Clock freeze = byClass == null ? null : byClass.get(finalOf);
            if (freeze != null && (mode == Mode.VOLATILE || initialising || guaranteed(s, o, freeze))) {
                frozen = freeze;
                forced = forced == null ? freeze : Clock.joined(forced, freeze);
            }
        }
        Clock visible = forced == null ? dependency : dependency == null ? forced : Clock.joined(dependency, forced);
        if (hoisting
                && mode == Mode.PLAIN
                && !latest
                && !initialising
                && site >= 0
                && finalOf == null
                && hoistingAt.test(site)) {
            Copies copies = s.copies.get(o == null ? STATICS : o);
            Copy copy = copies == null ? null : copies.at(field, site);
            // Not past a write by the JDK's code: it may be a call of this thread's own (Arrays.fill in the loop).
            if (copy != null && copy.asOf >= h.lastUnseen) {
                Object before = copy.value;
                if (copy.hoisted) {
                    return kept(before);
                }
                if (!Atomics.same(before, w.get(w.size() - 1).value())
                        && ctx.choose(
                                        "the read of " + describe + " hoisted out of its loop",
                                        List.of("read again", "keeps " + AddressDependencies.shown(before)),
                                        0.3)
                                == 1) {
                    copy.hoisted = true;
                    return kept(before);
                }
            }
        }
        int start =
                latest ? updated(s, h) : h.written(); // A read-modify-write reads one that has been made: no promise.
        Path path = null;
        boolean choosing = !latest && !initialising;
        // A volatile read returns a write that has been made: the last volatile write to the location (they are in
        // synchronisation order), or a later write outside it (a plain or release one) that it isn't forced past.
        // Unless
        // its thread has read one here that hasn't been made: then that, or a later one.
        int end = mode == Mode.VOLATILE && !readAhead(s, h) ? h.written() : w.size() - 1;
        if (latest
                && (readAhead(s, h)
                        || h.promises > 0
                                && Math.max(
                                                s.floor.getOrDefault(h, -1L),
                                                mode == Mode.VOLATILE ? fenceFloors.getOrDefault(h, -1L) : -1L)
                                        > w.get(h.written()).seq())) {
            // It reads what has been made, behind what its thread has read, or a full fence before it saw: no
            // execution.
            brokenPromise = true;
        }
        if (choosing) {
            start = 0;
            for (int i = w.size() - 1; i >= 0; i--) {
                Write x = w.get(i);
                if (x.thread() == PROMISED) {
                    continue; // Nothing forces a thread to have seen a write that hasn't been made.
                }
                if (x.thread() == EVERYONE
                        || x.epoch() <= s.clock.get(x.thread())
                        || (visible != null && x.epoch() <= visible.get(x.thread()))) {
                    start = i;
                    break;
                }
            }
            // Coherence: a thread's reads of a location never go backwards; a plain one's, through the same reference
            // path and back to the last compiler barrier.
            path = mode == Mode.PLAIN ? Path.of(sources) : null;
            Long last = path == null
                    ? h.lastRead.get(s.index)
                    : max(s.cohBound.get(h), readBy(path, s.cohByPath.getOrDefault(h, Map.of())));
            while (last != null
                    && (coherentPlainReads || mode != Mode.PLAIN)
                    && start < end
                    && w.get(start).seq() < last) {
                start++;
            }
            Long floor = s.floor.get(h); // Past a full fence: what the fences and volatile accesses before it saw.
            while (floor != null && start < end && w.get(start).seq() < floor) {
                start++;
            }
            // In the synchronisation order, with the full fences: past the last volatile write and what came before
            // the last full fence (here).
            long synchronised = mode != Mode.VOLATILE ? -1 : Math.max(h.lastVolatile, fenceFloors.getOrDefault(h, -1L));
            while (start < end && w.get(start).seq() < synchronised) {
                start++;
            }
            if (h.promises > 0 && w.get(end).seq() < Math.max(floor == null ? -1 : floor, synchronised)) {
                brokenPromise = true; // It reads what has been made, behind what it has to have seen, which hasn't.
            }
            if (h.staleStreak.getOrDefault(s.index, 0) >= EVENTUAL_VISIBILITY) {
                start = end;
            }
            start = Math.min(Math.max(start, w.size() - depth), end);
        }
        int pick = choosing ? end : start;
        if (promise != null) {
            // Chosen before the step (promises): a write at the end of the history that some other thread has to
            // make. If the location has one of this value already, it is that one.
            Object value = promise[0];
            pick = -1;
            for (int i = 0; i < w.size(); i++) {
                if (w.get(i).thread() == PROMISED && Atomics.same(w.get(i).value(), value)) {
                    pick = i;
                }
            }
            if (pick < 0) {
                w.add(new Write(value, PROMISED, 0, h.next(), null, null, 0, new Promise(promisesMade++)));
                h.promises++;
                promisesOpen++;
                pick = w.size() - 1;
            }
        } else if (choosing && start < end) {
            // The usual first: the latest write, then staler and staler.
            List<String> values = new ArrayList<>();
            for (int i = end; i >= start; i--) {
                values.add(String.valueOf(
                        w.get(i).value() == null
                                        || !AddressDependencies.carries(w.get(i).value())
                                ? w.get(i).value()
                                : w.get(i).value().getClass().getSimpleName()));
            }
            pick = end - ctx.choose("read of " + describe, values, 0.3);
        }
        Write seen = w.get(pick);
        long derives = seen.derives();
        if (seen.thread() == PROMISED) {
            // Read before it is written: the write that keeps it mustn't come after this read, or derive from it.
            derives |= seen.promise().bit;
            // An acquiring read has acquired already what the write releases, as if a fence had followed it.
            int fences = mode == Mode.ACQUIRE || mode == Mode.VOLATILE ? s.acquireFences - 1 : s.acquireFences;
            seen.promise().readers.add(new int[] {s.index, s.clock.tick(s.index), fences});
        }
        s.deps.loaded(site, derives);
        if (mode == Mode.ACQUIRE || mode == Mode.VOLATILE) {
            s.deps.raise(derives); // Every later write is after an acquiring load.
        }
        if (hoisting && mode == Mode.PLAIN && !latest && site >= 0 && finalOf == null && hoistingAt.test(site)) {
            s.copies
                    .computeIfAbsent(o == null ? STATICS : o, Copies::new)
                    .read(field, site, seen.value(), w.get(w.size() - 1).seq());
        }
        h.lastRead.merge(s.index, seen.seq(), Math::max);
        Long had = s.cohAll.get(h);
        if (had == null || had < seen.seq()) {
            s.cohAll.put(h, seen.seq());
            s.cohRisen.add(h);
        }
        if (!coherentPlainReads) {
            (mode == Mode.ACQUIRE || mode == Mode.VOLATILE ? s.floor : s.readSinceFence)
                    .merge(h, seen.seq(), Math::max);
        }
        if (mode == Mode.PLAIN && !latest) {
            s.cohByPath
                    .computeIfAbsent(h, k -> new HashMap<>())
                    .merge(path != null ? path : Path.of(sources), seen.seq(), Math::max);
        } else {
            s.cohBound.merge(h, seen.seq(), Math::max);
        }
        // One not yet written too: past a full fence, what a thread that has passed one since writes comes after it.
        observed(s, h, seen.seq());
        if (mode == Mode.VOLATILE) {
            raiseFenceFloor(h, seen.seq());
        }
        if (pick < end) {
            h.staleStreak.merge(s.index, 1, Integer::sum);
        } else {
            h.staleStreak.remove(s.index);
        }
        if (mode == Mode.VOLATILE && h.volatileReleases != null) {
            s.clock.join(h.volatileReleases);
            s.deps.raise(h.volatileDerives);
        }
        if (seen.release() != null && (mode == Mode.ACQUIRE || mode == Mode.VOLATILE)) {
            s.clock.join(seen.release());
        } else if (seen.release() != null) {
            s.seenReleases.join(seen.release());
        }
        acquired(s, seen);
        if (AddressDependencies.carries(seen.value())) {
            // 17.5.1: what a frozen final references is at least as new as the freeze, and so is everything reached
            // from it, through plain fields too.
            Clock reach = frozen == null ? deep : deep == null ? frozen : Clock.joined(deep, frozen);
            if (reach != null) {
                s.deepViews.computeIfAbsent(seen.value(), Clock::new).join(reach);
            }
        }
        // What reads through the reference just loaded must see: what its write released, what its writer's reads
        // through
        // it saw (a reference passed on by a thread that got it from its publisher: Write#carried), and what got us to
        // it.
        Clock view = joined(joined(seen.release(), seen.carried()), dependency);
        s.tracker.loaded(seen.value(), site, view);
        return seen;
    }

    @Override
    public void handOver(Ctx ctx, Sites.HandOver call) {
        state(ctx).tracker.handOver(call);
    }

    @Override
    public void parameter(Ctx ctx, Object value, Sites.Parameter parameter) {
        state(ctx).tracker.parameter(value, parameter);
    }

    /** A load site of a field: where a hoisted read is kept. */
    private record At(String field, int site) {}

    /** What has the static fields' copies in {@link ThreadState#copies}. */
    private static final Object STATICS = new Object();

    /** What a thread's last read at a site returned, and whether the compiler keeps it in a register from then on. */
    static final class Copy {
        Object value;
        boolean hoisted;
        /** The {@code seq} of the latest write to the location when it was made. */
        long asOf;
    }

    /**
     * One thread's reads of one object, by site. By the field's simple name first, as a write ends those of every field
     * of its simple name: looking for them among all of an array's was a walk of the array for each of its writes.
     */
    static final class Copies {
        private final Map<String, Map<At, Copy>> bySimpleName = new HashMap<>();

        Copy at(String field, int site) {
            Map<At, Copy> of = bySimpleName.get(simpleName(field));
            return of == null ? null : of.get(new At(field, site));
        }

        void read(String field, int site, Object value, long asOf) {
            Copy copy = bySimpleName
                    .computeIfAbsent(simpleName(field), k -> new HashMap<>(4))
                    .computeIfAbsent(new At(field, site), k -> new Copy());
            copy.value = value;
            copy.hoisted = false;
            copy.asOf = asOf;
        }

        /** A compiler keeps no stale register copy of a field across the thread's own store to it. */
        void wrote(String field) {
            bySimpleName.remove(simpleName(field));
        }

        /** Leaves the reads that a compiler has moved out of their loop; whether there are any. */
        boolean keepHoisted() {
            bySimpleName.values().removeIf(of -> {
                of.values().removeIf(copy -> !copy.hoisted);
                return of.isEmpty();
            });
            return !bySimpleName.isEmpty();
        }

        private static String simpleName(String field) {
            return field.substring(field.lastIndexOf('.') + 1);
        }
    }

    /** A plain read's reference path ({@code Sites} sources), compared by content. */
    static final class Path {
        private static final Path NONE = new Path(null);
        private final int[] sources;
        private final int hash;

        private Path(int[] sources) {
            this.sources = sources;
            this.hash = Arrays.hashCode(sources);
        }

        static Path of(int[] sources) {
            return sources == null ? NONE : new Path(sources);
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Path p
                    && (this == p || sources != null && p.sources != null && Arrays.equals(sources, p.sources));
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    /** The join of two views, null for nothing: either one itself if it covers the other (views aren't changed once made). */
    private static Clock joined(Clock a, Clock b) {
        return a == null ? b : b == null || a.covers(b) ? a : b.covers(a) ? b : Clock.joined(a, b);
    }

    /**
     * The latest write a read through {@code path} is bound by: what reads through it have read, and those that don't say where
     * their reference came from (a VarHandle's), which may be through any path. Such a one itself is bound by every path's.
     */
    private static Long readBy(Path path, Map<Path, Long> byPath) {
        if (path != Path.NONE) {
            return max(byPath.get(path), byPath.get(Path.NONE));
        }
        Long latest = null;
        for (Long read : byPath.values()) {
            latest = max(latest, read);
        }
        return latest;
    }

    private static Long max(Long a, Long b) {
        return a == null ? b : b == null ? a : Long.valueOf(Math.max(a, b));
    }

    /** A value a hoisted read keeps in a register: no write of the location's, and nothing it released. */
    private static Write kept(Object value) {
        return new Write(value, EVERYONE, 0, -1, null, null);
    }

    /** Whether reads of {@code o}'s fields or elements are ordered after the loads that gave the reference. */
    private boolean ordersDependencies(Object o) {
        if (scopes.isEmpty()) {
            return dependencyOrdering || JDK_OWNED.get(o.getClass());
        }
        return scopedOrdering.computeIfAbsent(o.getClass(), c -> {
            Class<?> k = c;
            while (k.isArray()) {
                k = k.getComponentType();
            }
            // A JDK copy by the JDK class's own name (which it shows: Program.isCopy), as a scope names it.
            Boolean scoped = scopes.get(Scoped.key(), k.getName());
            return scoped != null ? scoped : dependencyOrdering || JDK_OWNED.get(c);
        });
    }

    /**
     * A class whose scope orders dependencies in its program's JDK table ({@link JdkTable#ordersDependencies}: the
     * JDK's copies, code written for what HotSpot gives), or an array of them. Per class: a copy is its program's.
     */
    private static final ClassValue<Boolean> JDK_OWNED = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> c) {
            Class<?> k = c;
            while (k.isArray()) {
                k = k.getComponentType();
            }
            return Program.loaderOf(k) instanceof Program.Loader l
                    && l.program().jdk().ordersDependencies(Program.definedName(k));
        }
    };

    /**
     * A read-modify-write comes right after the write it reads: the latest made, or (a departure) an older one, if every
     * write since could have been placed after it had it been made first ({@link #place}): those of other threads that it
     * doesn't happen after, that its thread hasn't seen, and that are no read-modify-write's, nor volatile if it is.
     */
    @Override
    public Object toUpdate(
            Ctx ctx, Object o, String field, Object actual, Mode mode, boolean initialising, String describe) {
        ThreadState s = state(ctx);
        s.update = null;
        if (initialising) {
            return actual;
        }
        History h = history(o, field);
        sync(o, h, actual);
        List<Write> w = h.writes;
        int last = h.written();
        if (last == 0 || h.staleStreak.getOrDefault(s.index, 0) >= EVENTUAL_VISIBILITY) {
            return actual;
        }
        long seen = Math.max(h.lastExclusive, Math.max(s.observed.getOrDefault(h, -1L), s.floor.getOrDefault(h, -1L)));
        if (mode == Mode.VOLATILE) {
            seen = Math.max(seen, Math.max(h.lastVolatile, fenceFloors.getOrDefault(h, -1L)));
        }
        List<Write> older = new ArrayList<>();
        Clock visible = null;
        for (int i = last; i >= 1 && last - i < depth; i--) {
            Write x = w.get(i);
            if (x.seq() <= seen) {
                break;
            }
            if (x.thread() != PROMISED) {
                if (x.thread() == EVERYONE || x.thread() == s.index || x.epoch() <= s.clock.get(x.thread())) {
                    break;
                }
                if (i == last && o != null) { // What its read is forced to see, as any other through this reference.
                    visible = joined(
                            s.deepViews.get(o), ordersDependencies(o) ? s.tracker.dependency(o, null, -1) : null);
                }
                if (visible != null && x.epoch() <= visible.get(x.thread())) {
                    break;
                }
            }
            if (x.seq() - w.get(i - 1).seq() < 2) {
                break;
            }
            if (w.get(i - 1).thread() != PROMISED) {
                older.add(w.get(i - 1));
            }
        }
        if (older.isEmpty()) {
            return actual;
        }
        List<String> options = new ArrayList<>();
        options.add("last");
        for (Write x : older) {
            options.add("right after "
                    + (AddressDependencies.carries(x.value())
                            ? x.value().getClass().getSimpleName()
                            : String.valueOf(x.value())));
        }
        int chosen = ctx.choose("coherence order of the update of " + describe, options, 0.3);
        if (chosen == 0) {
            return actual;
        }
        s.update = older.get(chosen - 1);
        return s.update.value();
    }

    /**
     * A read-modify-write reads the latest write in every mode (it is atomic; or the one {@link #toUpdate} chose), acquiring what that write released if
     * its mode acquires. What it writes carries its writer's clock if its mode releases, and in every mode the release
     * clock of the write it read (C11's release sequence: an acquire that reads it synchronises with that release).
     */
    @Override
    public Object readModifyWrite(
            Ctx ctx,
            Object o,
            String field,
            Object before,
            Object after,
            boolean wrote,
            Mode mode,
            int site,
            boolean initialising,
            String describe) {
        Mode reads = mode == Mode.ACQUIRE || mode == Mode.VOLATILE ? mode : Mode.PLAIN;
        Write seen = see(ctx, o, field, before, reads, site, null, initialising, describe, null, true);
        if (wrote) {
            write(
                    ctx,
                    o,
                    field,
                    before,
                    after,
                    mode == Mode.RELEASE || mode == Mode.VOLATILE ? mode : Mode.PLAIN,
                    initialising,
                    -1,
                    seen.release(),
                    true);
        }
        state(ctx).update = null;
        return wrote ? history(o, field).real : before;
    }

    @Override
    public void notUpdated(Ctx ctx) {
        state(ctx).update = null;
    }

    /** Where the write is that a read-modify-write of {@code s} reads. */
    private static int updated(ThreadState s, History h) {
        int i = h.written();
        while (s.update != null && h.writes.get(i) != s.update) {
            i--;
        }
        return i;
    }

    /**
     * Fences as C11 (and the JDK's access modes) have them: after a release (or store-store) fence, plain writes
     * publish what happened before it; an acquire (or load-load) fence takes what the plain reads before it saw
     * released. A full fence is both, and full fences and volatile accesses are totally ordered together (C++20's
     * SC fences): a read after a full fence doesn't return a write older than one read or written before an earlier
     * full fence or by an earlier volatile access, at that location. That reaches the threads that fence, not those
     * that only happen after them.
     */
    @Override
    public void fence(Ctx ctx, Fence fence) {
        ThreadState s = state(ctx);
        if (fence != Fence.STORE_STORE && fence != Fence.RELEASE) {
            compilerBarrier(ctx);
        }
        if (fence == Fence.ACQUIRE || fence == Fence.LOAD_LOAD || fence == Fence.FULL) {
            s.clock.join(s.seenReleases);
            s.acquireFences++;
            // Plain reads may go backwards then, but not past a fence that keeps the reads before it before those after
            // it.
            s.readSinceFence.forEach((h, seq) -> s.floor.merge(h, seq, Math::max));
            s.readSinceFence.clear();
        }
        if (fence != Fence.STORE_STORE) {
            // Each keeps the loads before it before the stores after it. (The JDK's loadLoadFence is specified to order
            // later loads only, but HotSpot's is its acquireFence.)
            s.deps.fence();
        }
        if (fence == Fence.FULL) {
            acquire(ctx, FENCES);
            release(ctx, FENCES);
            // Coherence across the order of full fences and volatile accesses (C++20's SC fences): what was read or
            // written before one, a read after a later one doesn't go behind, at that location.
            for (History h : s.observedRisen) {
                raiseFenceFloor(h, s.observed.get(h));
            }
            s.observedRisen.clear();
            takeFenceFloors(s);
        }
        if (fence == Fence.RELEASE || fence == Fence.STORE_STORE || fence == Fence.FULL) {
            s.clock.tick(s.index);
            s.fenceRelease = s.clock.copy();
        }
    }

    private static final Object FENCES = "fences";
    /**
     * Per location, the latest write read or made before a full fence, or by a volatile access: a read after a later
     * full fence returns that write or a later one.
     */
    private final Map<History, Long> fenceFloors = new IdentityHashMap<>();

    /**
     * The locations whose {@link #fenceFloors} entry has risen, in order, the first of them the {@link
     * #floorsForgotten}th of the run: a full fence takes those since its thread's last one, not every location's, as
     * the JDK's calls that may synchronise are fences too, and a parser may make one for each character it reads.
     */
    private final List<History> floorsRaised = new ArrayList<>();

    private long floorsForgotten;

    private static void observed(ThreadState s, History h, long seq) {
        Long had = s.observed.get(h);
        if (had == null || had < seq) {
            s.observed.put(h, seq);
            s.observedRisen.add(h);
        }
    }

    private void raiseFenceFloor(History h, long seq) {
        Long had = fenceFloors.get(h);
        if (had != null && had >= seq) {
            return;
        }
        fenceFloors.put(h, seq);
        if (floorsRaised.size()
                > 1024 + 2 * fenceFloors.size()) { // A thread that hasn't taken them takes every location's.
            floorsForgotten += floorsRaised.size();
            floorsRaised.clear();
        }
        floorsRaised.add(h);
    }

    private void takeFenceFloors(ThreadState s) {
        if (s.floorsTaken < floorsForgotten) {
            s.floor.putAll(fenceFloors); // They only rise.
        } else {
            for (History h : floorsRaised.subList((int) (s.floorsTaken - floorsForgotten), floorsRaised.size())) {
                s.floor.put(h, fenceFloors.get(h));
            }
        }
        s.floorsTaken = floorsForgotten + floorsRaised.size();
    }

    /** The end of a constructor of {@code declaringClass}: the final fields it declares freeze (17.5). */
    @Override
    public void freeze(Ctx ctx, Object o, String declaringClass, boolean initialising) {
        ThreadState s = state(ctx);
        s.clock.tick(s.index);
        freezes.computeIfAbsent(o, HashMap::new)
                .putIfAbsent(declaringClass, initialising ? new Clock() : s.clock.copy());
    }

    /** Whether the thread got {@code o}'s reference by way of a write that the freeze happened before. */
    private static boolean guaranteed(ThreadState s, Object o, Clock freeze) {
        Clock view = s.finalViews.get(o);
        return view == null || view == PUBLISHED || view.covers(freeze) || s.clock.covers(freeze);
    }

    /** The thread has read a reference from {@code seen}: what that write published of the object's freezes. */
    private void acquired(ThreadState s, Write seen) {
        Object value = seen.value();
        if (!AddressDependencies.carries(value)
                || !freezes.containsKey(value)
                        && seen.publisher() == null
                        && s.finalViews.get(value) == null
                        && !declaresFinals(value.getClass())) {
            return;
        }
        if (seen.thread() == EVERYONE) {
            s.finalViews.put(value, PUBLISHED);
            return;
        }
        Clock view = s.finalViews.get(value);
        if (view == PUBLISHED) {
            return;
        }
        if (view == null) {
            view = new Clock();
            s.finalViews.put(value, view);
        }
        if (seen.publisher() != null) {
            view.join(seen.publisher()); // Before any freeze, a write publishes none of them.
        }
    }

    private static final ClassValue<Boolean> DECLARES_FINALS = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> c) {
            for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
                for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                    int m = f.getModifiers();
                    if (java.lang.reflect.Modifier.isFinal(m) && !java.lang.reflect.Modifier.isStatic(m)) {
                        return true;
                    }
                }
            }
            return false;
        }
    };

    private static boolean declaresFinals(Class<?> c) {
        return DECLARES_FINALS.get(c);
    }

    @Override
    public boolean promises(Ctx ctx, Object o, String field, Mode mode, String describe) {
        if (!loadBuffering || mode != Mode.PLAIN && mode != Mode.OPAQUE) {
            return false;
        }
        Map<String, History> byField = o == null ? statics : histories.get(o);
        List<Object> promisable = promisable(byField == null ? null : byField.get(field), field);
        if (promisable.isEmpty()) {
            return false;
        }
        int chosen = Promises.choose(ctx, describe, promisable, promisesOffered++);
        state(ctx).promise = chosen == 0 ? null : new Object[] {promisable.get(chosen - 1)};
        return chosen != 0;
    }

    /** The constants the program stores to this field that a read here may be promised: those not promised here already. */
    private List<Object> promisable(History h, String field) {
        List<Object> constants = sites.constants(field, loaded);
        if (constants.isEmpty() || promisesMade >= Promises.MAX) {
            return List.of();
        }
        if (h == null || h.promises == 0) {
            return constants;
        }
        List<Object> out = new ArrayList<>(constants);
        for (Write w : h.writes) {
            if (w.thread() == PROMISED) {
                out.removeIf(c -> Atomics.same(c, w.value())); // That one is in the history, to be read as a write.
            }
        }
        return out;
    }

    /**
     * Whether a write by {@code s} ordered after the promises {@code derives}, releasing {@code release} (null: nothing),
     * may be the one a promise's readers read. Not if it comes after such a read: by happens-before, or by the promises
     * it is ordered after, directly or by way of a promise already kept ({@link Promises.Order}).
     * Nor if it releases and a reader has passed an acquire fence since its read: that would have acquired it.
     */
    private boolean keeps(ThreadState s, Promise promise, long derives, Clock release) {
        if ((promiseOrder.closure(derives) & promise.bit) != 0) {
            return false; // It would justify itself.
        }
        for (int[] reader : promise.readers) {
            if (reader[0] == s.index || s.clock.get(reader[0]) >= reader[1]) {
                return false; // The read happens before this write.
            }
            if (release != null && byIndex(reader[0]).acquireFences > reader[2]) {
                return false; // The reader's acquire fence came first, and would have taken what this write releases.
            }
        }
        return true;
    }

    /**
     * Where in {@code h} the promise is that a write of {@code value} by {@code s} may keep: -1 for none. The write comes
     * there in the location's order, though others made since come later, if the thread could have placed it there itself
     * ({@link #place}): it hasn't seen the promised write or a later one, nor happens after one.
     */
    private int promised(ThreadState s, History h, Object value, boolean exclusive) {
        if (h.promises == 0) {
            return -1;
        }
        List<Write> w = h.writes;
        if (exclusive) { // Right after the write it read, or not at all.
            int next = updated(s, h) + 1;
            return next < w.size()
                            && Atomics.same(w.get(next).value(), value)
                            && s.floor.getOrDefault(h, -1L) < w.get(next).seq()
                    ? next
                    : -1;
        }
        long seen = Math.max(s.observed.getOrDefault(h, -1L), s.floor.getOrDefault(h, -1L));
        for (int i = w.size() - 1; i >= 0 && w.get(i).seq() > seen; i--) {
            Write x = w.get(i);
            if (x.thread() == PROMISED) {
                if (Atomics.same(x.value(), value)) {
                    return i;
                }
            } else if (x.thread() == EVERYONE || x.thread() == s.index || x.epoch() <= s.clock.get(x.thread())) {
                return -1;
            }
        }
        return -1;
    }

    private ThreadState byIndex(int index) {
        for (ThreadState t : threads.values()) {
            if (t.index == index) {
                return t;
            }
        }
        throw new IllegalStateException("no thread " + index);
    }

    /**
     * Where in the location's coherence order a plain, opaque or release write goes: last (the usual), or before
     * some of the latest writes (a departure, 2+2W), so that a write made later than another is older in coherence order. Only
     * before writes by other threads that it doesn't happen after, that the thread hasn't read or passed a full fence
     * or volatile access after (it would then be behind what it saw), nor a read-modify-write's. Where the latest are only
     * promised, last is before those the thread hasn't read: a write of its own, still to come, may be what keeps one. After
     * them is a departure. A volatile write may be passed: only volatile accesses are in the synchronisation order, and a plain write that
     * doesn't happen after one may be before it in coherence order (a volatile read after it still returns it or
     * a later write). A volatile write goes after the volatile ones, and what they and full fences saw, but may go
     * before a plain or release one. A thread's later reads see it as their clocks allow, as any other write: coherence holds for
     * every reader.
     */
    private int place(Ctx ctx, ThreadState s, History h, String field, Mode mode) {
        List<Write> w = h.writes;
        long seen = Math.max(h.lastExclusive, Math.max(s.observed.getOrDefault(h, -1L), s.floor.getOrDefault(h, -1L)));
        if (mode == Mode.VOLATILE) {
            seen = Math.max(seen, Math.max(h.lastVolatile, fenceFloors.getOrDefault(h, -1L)));
        }
        int n = 0, ahead = 0; // How many it may go before, and how many of those, from the last, are only promised.
        for (int i = w.size() - 1; i >= 1 && n < depth; i--, n++) {
            Write x = w.get(i);
            if (x.thread() == EVERYONE
                    || x.thread() != PROMISED && (x.thread() == s.index || x.epoch() <= s.clock.get(x.thread()))
                    || x.seq() <= seen
                    || x.seq() - w.get(i - 1).seq() < 2) {
                break;
            }
            if (x.thread() == PROMISED && ahead == n) {
                ahead++;
            }
        }
        if (n == 0) {
            return w.size();
        }
        List<String> options = new ArrayList<>();
        options.add("last");
        for (int i = 1; i <= n - ahead; i++) {
            options.add("before " + i + " later write(s)");
        }
        for (int i = 1; i <= ahead; i++) {
            options.add("after " + i + " write(s) read before they are made");
        }
        int chosen = ctx.choose("coherence order of the write to " + field, options, 0.3);
        return w.size() - ahead + (chosen <= n - ahead ? -chosen : chosen - (n - ahead));
    }

    @Override
    public Object write(
            Ctx ctx, Object o, String field, Object old, Object value, Mode mode, boolean initialising, int site) {
        return write(ctx, o, field, old, value, mode, initialising, site, null, false);
    }

    /**
     * @param carried a release clock the write carries on whatever its mode (a release sequence's); null for none
     * @param exclusive a read-modify-write's: right after the write it read, which is the latest
     */
    private Object write(
            Ctx ctx,
            Object o,
            String field,
            Object old,
            Object value,
            Mode mode,
            boolean initialising,
            int site,
            Clock carried,
            boolean exclusive) {
        ThreadState s = state(ctx);
        History h = history(o, field);
        sync(o, h, old);
        h.real = value;
        // Before the return below: what an initialiser that is no step (an interface's) writes, its thread writes.
        if (hoisting) {
            if (mode != Mode.PLAIN) {
                s.copies.clear(); // HotSpot's C2 keeps no field in a register across a volatile, release or opaque
                // store.
            } else {
                Copies copies = s.copies.get(o == null ? STATICS : o);
                if (copies != null) {
                    copies.wrote(field);
                }
            }
        }
        if (initialising) {
            h.writes.add(new Write(
                    value, EVERYONE, 0, h.next(), null, null)); // The class's initialisation lock publishes it.
            return value;
        }
        int epoch = s.clock.tick(s.index);
        Clock release = mode == Mode.RELEASE || mode == Mode.VOLATILE
                ? s.clock.copy()
                : s.fenceRelease == null ? null : s.fenceRelease.copy();
        if (carried != null) {
            release = release == null ? carried.copy() : release.join(carried);
        }
        // A release is after every load before it; any other write, after those it depends on and those fenced.
        long derives = mode == Mode.RELEASE || mode == Mode.VOLATILE ? s.deps.all() : s.deps.before(site);
        // A reference written carries what this thread's reads through it were ordered after (the loads that gave it
        // the
        // reference: the write's data dependency), for reads through it by whoever reads this write, this thread
        // included. A data dependency orders the write after those loads on every CPU a JVM runs on (ARMv8's dob has
        // data, and (addr|data);rfi for the writer's own read back), and no compiler breaks it for a reference.
        Clock dependent = AddressDependencies.carries(value) && ordersDependencies(value)
                ? s.tracker.dependency(value, null)
                : null;
        int kept = mode == Mode.PLAIN || mode == Mode.OPAQUE ? promised(s, h, value, exclusive) : -1;
        Write last = kept < 0 ? null : h.writes.get(kept);
        if (last != null && keeps(s, last.promise(), derives, release)) {
            // The write a read was promised: it takes the promise's place in the location's order. Its readers
            // have seen it (their later writes here go after it), and now what it releases, for their acquire fences.
            if (release != null) {
                for (int[] reader : last.promise().readers) {
                    byIndex(reader[0]).seenReleases.join(release);
                }
            }
            h.writes.set(kept, new Write(value, s.index, epoch, last.seq(), release, null, derives, null, dependent));
            promiseOrder.kept(last.promise().bit, derives);
            h.promises--;
            promisesOpen--;
            observed(s, h, last.seq());
            if (exclusive) {
                h.lastExclusive = last.seq(); // As below: nothing goes between it and the write it read.
            }
            h.real = h.writes.get(h.written()).value();
            return h.real;
        }
        // A read-modify-write's goes right after the one it read, so before any that is only promised.
        int at = exclusive ? updated(s, h) + 1 : place(ctx, s, h, field, mode);
        if (at < h.writes.size()
                && h.writes.get(at).seq() - h.writes.get(at - 1).seq() < 2) {
            brokenPromise = true; // Hundreds of read-modify-writes before one promise: no numbers are left there.
            at = h.writes.size();
        }
        long seq;
        if (at == h.writes.size()) {
            seq = h.next();
        } else {
            // Half way; before a promise nearer the write it follows, as there may be many more to come there.
            long before = h.writes.get(at - 1).seq(), gap = h.writes.get(at).seq() - before;
            seq = before + (h.writes.get(at).thread() == PROMISED ? gap / 64 + 1 : gap / 2);
        }
        h.writes.add(
                at,
                new Write(
                        value,
                        s.index,
                        epoch,
                        seq,
                        release,
                        value != null && freezes.containsKey(value) ? s.clock.copy() : null,
                        derives,
                        null,
                        dependent));
        observed(s, h, seq);
        if (mode == Mode.VOLATILE) {
            raiseFenceFloor(h, seq);
            h.lastVolatile = Math.max(h.lastVolatile, seq);
            h.volatileReleases = h.volatileReleases == null ? release.copy() : h.volatileReleases.join(release);
            h.volatileDerives |= derives;
        }
        if (exclusive) {
            h.lastExclusive = seq;
        }
        if (h.writes.size() > 2 * depth) {
            h.writes.subList(0, Math.min(h.writes.size() - depth, h.written())).clear(); // One that is made stays.
        }
        // Placed before later writes, it isn't what memory is to hold: the last write made still is.
        h.real = h.writes.get(h.written()).value();
        return h.real;
    }
}

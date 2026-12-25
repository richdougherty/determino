package nz.rd.determino.internal.sandbox;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.internal.sandbox.Sites.Site;
import nz.rd.determino.run.Outcome;

/**
 * HotSpot's compiler layer, over whichever hardware model the run has: what C2 may do to the program's plain
 * accesses (hoist a read out of a loop, schedule a load earlier or a store ahead of others, promise a load the
 * value a later write gives it) and the barriers where it may not. It also answers, per class of code, which of
 * the scenario's anomalies apply there. The JMM and ARM models keep their own conditions and ask this class
 * whether the layer is on at a site.
 *
 * <p>What it leaves out, or takes more widely than C2 does:
 * <ul>
 *   <li>C2 sinks a store out of a loop, and hoists one that the loop doesn't change. Neither is made as such: a sunk
 *       store is one scheduled after later stores, and one moved before the loop's loads is a promised load. Only a
 *       store sunk past a loop that never ends is missed.
 *   <li>C2 keeps the stores to one type of array in order, as they share an alias slice. Here two of them may change
 *       places. No probe has shown it either way.
 *   <li>A read of an array's element is never promised a value.
 *   <li>C2 doesn't inline a megamorphic call; here it is taken as inlined. It inlines recursion one level; here none.
 * </ul>
 *
 * <p>Set for some classes only, the layer widens what their code does and nothing else: a volatile access, a lock or a
 * call in any class's code still orders what is around it. A part (load scheduling, say) applies where the layer does,
 * so one that is on only where the layer isn't applies nowhere, and nothing says so. A search leaves out as little as
 * if the option were on everywhere.
 */
final class CompilerLayer {
    private final Machine machine;

    CompilerLayer(Machine machine) {
        this.machine = machine;
    }

    // ---- which anomalies apply to which class's code ----

    /** Marks a class's entry in {@link #codeFlags} as asked, so that one with no anomaly isn't asked again. */
    private static final int ASKED = 1 << 30;

    /**
     * {@link MachineConfig.MemoryConfig#codeScopes}' answers, by {@link Sites#codeId}, as a bit per {@link ScopedAnomaly} (by ordinal):
     * 0 until asked. One array read at an access.
     */
    private int[] codeFlags = new int[64];

    private int unknownCodeFlags;

    /** Whether {@code anomaly} applies to the code of the class {@code codeId} ({@link Sites.Site#codeId}; -1: not known). */
    boolean scoped(int codeId, ScopedAnomaly anomaly) {
        int f;
        if (codeId < 0) {
            f = unknownCodeFlags;
            if (f == 0) {
                f = unknownCodeFlags =
                        flags(machine.config.memory().codeScopes().at(null));
            }
        } else {
            if (codeId >= codeFlags.length) {
                codeFlags = Arrays.copyOf(codeFlags, Math.max(codeId + 1, codeFlags.length * 2));
            }
            f = codeFlags[codeId];
            if (f == 0) {
                f = codeFlags[codeId] =
                        flags(machine.config.memory().codeScopes().at(machine.program.sites.code(codeId)));
            }
        }
        return (f & 1 << anomaly.ordinal()) != 0;
    }

    private static int flags(Set<ScopedAnomaly> anomalies) {
        int f = ASKED;
        for (ScopedAnomaly a : anomalies) {
            f |= 1 << a.ordinal();
        }
        return f;
    }

    private static int code(Site site) {
        return site == null ? -1 : site.codeId();
    }

    /** Whether {@code anomaly} is on for some class's code (for every class, without scopes). */
    private boolean on(ScopedAnomaly anomaly) {
        boolean[] on = this.on;
        if (on == null) {
            on = new boolean[ScopedAnomaly.values().length];
            for (ScopedAnomaly a : ScopedAnomaly.values()) {
                on[a.ordinal()] = machine.config.memory().on(a);
            }
            this.on = on;
        }
        return on[anomaly.ordinal()];
    }

    /** {@link #on}'s answers, by ordinal: the run's configuration, asked at every access. Made when first asked. */
    private boolean[] on;

    /** Whether {@code anomaly} applies at an access made by the code of the class {@code code}. */
    private boolean applies(ScopedAnomaly anomaly, int code) {
        return on(anomaly) && inScope(code, anomaly);
    }

    /** Whether {@code anomaly} applies to the code of the class {@code code}: always, without scopes. */
    boolean inScope(int code, ScopedAnomaly anomaly) {
        return machine.config.memory().codeScopes() == null || scoped(code, anomaly);
    }

    // Whether each anomaly is on for some class's code: the barriers and bookkeeping it needs are kept.

    boolean hoisting() {
        return on(ScopedAnomaly.HOISTING);
    }

    boolean loadBuffering() {
        return on(ScopedAnomaly.LOAD_BUFFERING);
    }

    boolean compiled() {
        return on(ScopedAnomaly.COMPILED);
    }

    boolean loadScheduling() {
        return on(ScopedAnomaly.LOAD_SCHEDULING);
    }

    // Whether each anomaly applies at an access made by a site's code. Without scopes, the run's one answer.

    boolean hoisting(Site site) {
        return applies(ScopedAnomaly.HOISTING, code(site));
    }

    boolean loadBuffering(Site site) {
        return applies(ScopedAnomaly.LOAD_BUFFERING, code(site));
    }

    boolean compiled(Site site) {
        return applies(ScopedAnomaly.COMPILED, code(site));
    }

    boolean storeScheduling(Site site) {
        return applies(ScopedAnomaly.STORE_SCHEDULING, code(site));
    }

    boolean loadScheduling(Site site) {
        return applies(ScopedAnomaly.LOAD_SCHEDULING, code(site));
    }

    /** Whether a lock in the code of the class {@code code} that never escapes its method is elided. */
    boolean lockElision(int code) {
        return applies(ScopedAnomaly.LOCK_ELISION, code);
    }

    /** Whether two synchronized blocks in a row in the code of the class {@code code} may be coarsened. */
    boolean lockCoarsening(int code) {
        return applies(ScopedAnomaly.LOCK_COARSENING, code);
    }

    /** Whether reads at a load site may be hoisted (for {@link Jmm}). */
    boolean hoistingAt(int site) {
        return hoisting(machine.site(site));
    }

    /** Whether C2 may schedule the load at a load site (for {@link Arm}); -1: a site not known. */
    boolean loadSchedulingAt(int site) {
        return site < 0 ? loadScheduling(null) : loadScheduling(machine.site(site));
    }

    // ---- at each step ----

    /**
     * Before a step: a thread with a promise open waits for it at anything but a plain access (C2 doesn't move a
     * load below it), and once its promises are kept its held stores go into its buffer.
     */
    void beforeStep(Ctx ctx) {
        boolean plain = plainStep;
        plainStep = false;
        if (!machine.initialising(ctx) && (held != null || !openPromises.isEmpty())) {
            if (!plain) {
                awaitPromises(ctx); // Not a plain access: C2 doesn't move a load below it.
            }
            if (!heldBack(ctx)) {
                flushHeld(ctx);
            }
        }
    }

    /** A step about to be taken: a write to a location the thread has hoisted reads of ends them. */
    void stepping(Ctx ctx, Op op) {
        if (op.changes() && op.target() instanceof String location && hoistedAt.containsKey(ctx.id())) {
            forgetHoisted(ctx, location);
        }
    }

    /** A step's op, with what it changes or uses of the order in which writes reach memory, where that matters. */
    Op ordered(Op op) {
        if (machine.tso.on && loadScheduling() && !op.isLocal()) {
            // When a write reaches memory against another thread's compiler barrier decides what that thread's
            // plain loads may return (reordered): writes and every other access don't commute.
            op = op.changesAnything() ? op.changing(WRITES) : op.using(WRITES);
        }
        return op;
    }

    /** The op of a store reaching memory: with load scheduling, it takes a place in the order of writes. */
    Op reachingMemory(Op op) {
        return loadScheduling() ? op.changing(WRITES) : op;
    }

    // ---- compiler barriers ----

    /**
     * A call C2 makes rather than inlines (the rewriter found: too big, native, recursive), before and after: a compiler
     * barrier, with hoisting or the compiler layer on. Nothing moves across it and what a loop reads is read again; no
     * fence, no step. Without them, as before: compiled code isn't modelled.
     */
    void compiledCall(Ctx ctx) {
        if (!hoisting() && !compiled() || machine.initialising(ctx)) {
            return;
        }
        if (machine.model != null) {
            machine.model.compilerBarrier(ctx);
        }
        barrier(ctx);
    }

    /**
     * {@link Model#collected}, for the loads and register copies kept here. What a compiler has in a register is held on a JVM too,
     * and a loop that never sees a change goes on so after the collection: a read that was hoisted stays so.
     */
    void collected() {
        if (!openPromises.isEmpty()) {
            return;
        }
        histories.clear();
        floors.clear();
        loadTimes.clear();
        given.clear();
        lastRead.forEach((thread, objects) -> {
            WeakIdentityMap<Set<String>> hoisted = hoistedRead.get(thread);
            for (Object o : objects.keys()) {
                Set<String> kept = hoisted == null ? null : hoisted.get(o);
                if (kept == null || kept.isEmpty()) {
                    objects.remove(o);
                } else {
                    objects.get(o).keySet().retainAll(kept);
                }
            }
        });
    }

    /** A barrier the compiler can't keep a register copy across: an acquire, a volatile read, a fence, a call it can't see into. */
    void barrier(Ctx ctx) {
        storeBarrier(ctx); // Nor move a store across,
        loadBarrier(ctx); // nor a load.
        if (hoisting() && keepsRegisterCopies()) {
            lastRead.remove(ctx.id());
            hoistedRead.remove(ctx.id());
            hoistedAt.remove(ctx.id());
            given.remove(ctx.id());
        }
    }

    /**
     * Where the compiler keeps the order of stores (an acquire, a fence, a call it can't see into, the end of a
     * constructor that wrote a final): with {@link ScopedAnomaly#STORE_SCHEDULING}, no later store goes ahead of the thread's
     * buffered ones.
     */
    void storeBarrier(Ctx ctx) {
        settlePromises(ctx);
        machine.tso.storeBarrier(ctx);
    }

    /**
     * The thread makes an object that others may find: C2 has all its earlier stores made by then, so no later store goes ahead of
     * them. Loads aren't held. Only X86_64's stores: what C2 does here on ARM64 hasn't been looked at.
     */
    void newObject(Ctx ctx) {
        machine.tso.storeBarrier(ctx);
    }

    /** Where C2 can't move a load above: what the thread's loads return is no older than now. */
    void loadBarrier(Ctx ctx) {
        settlePromises(ctx);
        if (machine.tso.on && loadScheduling()) {
            loadBarriers.put(ctx.id(), clock);
        }
        if (machine.model instanceof Arm) {
            machine.model.compilerBarrier(ctx); // ARM's loads through aliases, likewise.
        }
    }

    /** {@link Machine#drain}, but not a barrier for the thread's loads: a drain the JVM does where compiled code has none. */
    void drainStores(Ctx ctx) {
        Long barrier = loadBarriers.get(ctx.id());
        machine.drain(ctx);
        if (barrier != null) {
            loadBarriers.put(ctx.id(), barrier);
        } else {
            loadBarriers.remove(ctx.id());
        }
    }

    // ---- hoisted reads under SEQUENTIAL, X86_64 and ARM64: the compiler's register copy of a plain field, as the
    // JMM's are ----

    private final Map<String, WeakIdentityMap<Map<String, Object>>> lastRead = new HashMap<>();
    private final Map<String, WeakIdentityMap<Set<String>>> hoistedRead = new HashMap<>();
    private static final Object STATICS = new Object();

    /**
     * A plain read at a site this thread has read at before may keep that value for good (a choice made once, when
     * the value has changed): the JIT's register copy, until a barrier ({@link #forgetHoisted}). As {@code Jmm}'s.
     */
    Object hoisted(Ctx ctx, Object o, Site site, int loadSite, Object value, String location) {
        if (loadSite < 0 || machine.initialising(ctx)) {
            return value;
        }
        Object key = o == null ? STATICS : o;
        String at = machine.program.sites.key(site) + "@" + loadSite;
        Map<String, Object> last = lastRead.computeIfAbsent(ctx.id(), k -> new WeakIdentityMap<>())
                .computeIfAbsent(key, HashMap::new);
        Set<String> kept = hoistedRead
                .computeIfAbsent(ctx.id(), k -> new WeakIdentityMap<>())
                .computeIfAbsent(key, HashSet::new);
        if (kept.contains(at)) {
            return last.get(at);
        }
        hoistedAt.computeIfAbsent(ctx.id(), k -> new HashMap<>()).put(location, new WeakReference<>(key));
        Object before = last.get(at);
        if (last.containsKey(at)
                && !Atomics.same(before, value)
                && !writtenUnseen(site)
                && ctx.choose(
                                "the read of " + location + " hoisted out of its loop",
                                List.of("read again", "keeps " + AddressDependencies.shown(before)),
                                0.3)
                        == 1) {
            kept.add(at);
            return before;
        }
        if (before != value && AddressDependencies.carries(value)) {
            loadedAnew(ctx, value);
        }
        last.put(at, value);
        return value;
    }

    /**
     * What a load of an element gave last. Weakly: a collection in the run takes what only this still holds, and an object that
     * is gone isn't the one that a later load reads.
     */
    private record Given(WeakReference<Object> array, int index, WeakReference<Object> value) {
        boolean is(Object array, int index, Object value) {
            return this.index == index && this.array.refersTo(array) && this.value.refersTo(value);
        }
    }

    /** By thread and load site: one each, however many arrays the site reads. */
    private final Map<String, Map<Integer, Given>> given = new HashMap<>();

    /**
     * An element's load, in code whose reads may be hoisted, gave {@code value}: as {@link #hoisted} has it of a field's, but that
     * an element's own value isn't kept. Of another array or another index than last time, it can't have been moved out of a
     * loop: it was loaded anew, whatever it gave.
     */
    void gave(Ctx ctx, Object array, int index, int loadSite, Object value) {
        if (loadSite < 0 || !AddressDependencies.carries(value) || machine.initialising(ctx)) {
            return;
        }
        Map<Integer, Given> bySite = given.computeIfAbsent(ctx.id(), k -> new HashMap<>());
        Given before = bySite.get(loadSite);
        if (before == null || !before.is(array, index, value)) {
            bySite.put(loadSite, new Given(new WeakReference<>(array), index, new WeakReference<>(value)));
            loadedAnew(ctx, value);
        }
    }

    /** How many objects and loads of elements are kept for {@link #hoisted}, for the tests. */
    int keptForHoisting() {
        return lastRead.values().stream().mapToInt(WeakIdentityMap::size).sum() + given.values().stream().mapToInt(Map::size).sum();
    }

    /**
     * A load gave the reference {@code to}, and what it gave at that place before, if anything, was another: a compiler doesn't
     * know that they are the same object, so it reads the object's fields through this one again. (Where it gave the same, it
     * may have been hoisted itself.) A read through a copy of the older reference would still be hoisted: not found.
     */
    private void loadedAnew(Ctx ctx, Object to) {
        Map<String, Object> last = of(lastRead, ctx, to);
        if (last != null) {
            last.clear(); // Not taken out: to may be the object just read.
        }
        Set<String> kept = of(hoistedRead, ctx, to);
        if (kept != null) {
            kept.clear();
        }
    }

    private static <V> V of(Map<String, WeakIdentityMap<V>> byThread, Ctx ctx, Object o) {
        WeakIdentityMap<V> its = byThread.get(ctx.id());
        return its == null ? null : its.get(o);
    }

    /**
     * Whether code not stepped inside writes the field: its class's own ({@code ArrayList.add}, the {@code modCount} that a
     * program's subclass reads). A new value may then be from a call that this thread made, which no read is hoisted past.
     */
    private boolean writtenUnseen(Site site) {
        String owner = site.owner().replace('.', '/');
        boolean copy = !ClassFacts.isGuest(owner) && machine.program.hasSurrogate(owner);
        return !machine.program.view(copy ? Program.SURROGATE + owner : owner).steppedInside();
    }

    /** Per thread, the locations it has read at a site that may be hoisted, with the object (its key above). */
    private final Map<String, Map<String, WeakReference<Object>>> hoistedAt = new HashMap<>();

    /**
     * The thread writes {@code location}: a compiler keeps no stale register copy of a field across its own store to
     * it (the load after is the value stored, or is made again), so its reads of it are no longer hoisted.
     */
    private void forgetHoisted(Ctx ctx, String location) {
        WeakReference<Object> at = hoistedAt.get(ctx.id()).remove(location);
        Object key = at == null ? null : at.get();
        if (key == null) {
            return;
        }
        String field = "." + location.substring(location.lastIndexOf('.') + 1) + "@";
        Map<String, Object> last = of(lastRead, ctx, key);
        if (last != null && !last.isEmpty()) {
            // A plain loop rather than removeIf: this is on every write.
            for (java.util.Iterator<String> it = last.keySet().iterator(); it.hasNext(); ) {
                if (it.next().contains(field)) {
                    it.remove();
                }
            }
        }
        Set<String> kept = of(hoistedRead, ctx, key);
        if (kept != null) {
            kept.removeIf(site -> site.contains(field));
        }
    }

    /**
     * Whether hoisted reads' register copies are kept here: under every model but the JMM, which hoists its own reads.
     * Under ARM (the CPU) the JIT's register copy is the machine's, as under SEQUENTIAL.
     */
    boolean keepsRegisterCopies() {
        return !(machine.model instanceof Jmm);
    }

    // ---- under X86_64 with the compiler layer: plain loads scheduled early, as C2 may ----

    /** One write as it reached memory, at {@code time} on {@link #clock}. */
    private record Written(Object value, long time) {}

    /**
     * What every write reaching memory changes, besides its location, with the compiler layer under X86_64. One for
     * every run: a search compares one run's ops with the next's.
     */
    static final Object WRITES = new Op.Ordering("the order of writes");
    /** How many writes have reached memory (that {@link #written} was told of). */
    private long clock;
    /** Each location's recent writes, oldest first: by object ({@link #STATICS} for statics), then field or {@code [i]}. */
    private final WeakIdentityMap<Map<String, List<Written>>> histories = new WeakIdentityMap<>();
    /** Each thread's {@link #clock} at its last compiler barrier: no load of it is scheduled before that. */
    private final Map<String, Long> loadBarriers = new HashMap<>();
    /**
     * Each thread's coherence floors: the time of the newest write it has read at a location, by object, then by field
     * and the sites its receiver came from ({@code #*}: its own writes, which bound every read of the location).
     */
    private final Map<String, WeakIdentityMap<Map<String, Long>>> floors = new HashMap<>();
    /** Each thread's address dependencies: no load through a reference is scheduled before the load that gave it. */
    private final Map<String, AddressDependencies<Long>> loadTimes = new HashMap<>();
    /** Writes kept per location: older ones are forgotten, so never returned (fewer outcomes, never a wrong one). */
    private static final int HISTORY = 16;

    /** The key of {@code field}'s floor that a thread's own writes set, made once: every write and read asks for it. */
    private String own(String field) {
        return ownFloors.computeIfAbsent(field, f -> f + "#*");
    }

    private final Map<String, String> ownFloors = new HashMap<>();

    /** {@code thread}'s store of {@code value} over {@code old} reached memory at {@code field} of {@code o}. */
    void written(String thread, Object o, String field, Object old, Object value) {
        Object key = o == null ? STATICS : o;
        List<Written> h =
                histories.computeIfAbsent(key, HashMap::new).computeIfAbsent(field, k -> new ArrayList<>());
        if (h.isEmpty() || !Atomics.same(h.get(h.size() - 1).value(), old)) {
            h.clear(); // Written where it wasn't told (a read-modify-write, the JDK's own): only what memory holds now.
            h.add(new Written(old, 0));
        }
        h.add(new Written(value, ++clock));
        if (h.size() > HISTORY) {
            h.remove(0);
        }
        floors.computeIfAbsent(thread, k -> new WeakIdentityMap<>())
                .computeIfAbsent(key, HashMap::new)
                .put(own(field), clock);
    }

    private AddressDependencies<Long> loadTimes(String thread) {
        return loadTimes.computeIfAbsent(thread, k -> new AddressDependencies<>(machine.program.sites, 0L, Math::max));
    }

    /** The load at {@code loadSite} has returned {@code value}, from memory as it is: what is loaded by way of it is later. */
    void loaded(Ctx ctx, Object value, int loadSite) {
        if (loadScheduling() && !machine.initialising(ctx)) {
            loadTimes(ctx.id()).loaded(value, loadSite, clock);
        }
    }

    /**
     * A read-modify-write by {@code ctx}'s thread, made on memory itself, has put {@code after} over {@code before}: another
     * thread's load that C2 scheduled ahead of it returns what it replaced.
     */
    void readModifyWrote(Ctx ctx, Object o, String field, Object before, Object after) {
        if (machine.tso.on && loadScheduling() && !machine.initialising(ctx) && !Atomics.same(before, after)) {
            written(ctx.id(), o, field, before, after);
        }
    }

    /**
     * A plain load of {@code field} of {@code o}, scheduled where C2 may have put it: any time since the thread's last
     * compiler barrier, after the load that gave it {@code o} (an address dependency), and no earlier than a write
     * the thread has already seen there or made itself (coherence). So each may return a write memory held then (a
     * choice), the newest first. {@code value} is what memory holds now.
     *
     * @param scheduled whether this load's code has load scheduling on. Off (it is on for other classes' code), the
     *     load is where the program has it and returns {@code value}; it is recorded all the same, since a later
     *     load that is scheduled may go neither before it through the reference it gave nor behind what it saw
     */
    Object reordered(
            Ctx ctx,
            Object o,
            String field,
            Object value,
            int loadSite,
            int[] sources,
            String location,
            boolean scheduled) {
        Object key = o == null ? STATICS : o;
        String thread = ctx.id();
        AddressDependencies<Long> deps = loadTimes(thread);
        Map<String, List<Written>> fields = histories.get(key);
        List<Written> h = fields == null ? null : fields.get(field);
        if (h == null || h.isEmpty() || !Atomics.same(h.get(h.size() - 1).value(), value)) {
            if (h != null) {
                h.clear(); // Written where it wasn't told: only what memory holds.
                loadedFrom(thread, clock);
            }
            deps.loaded(value, loadSite, clock);
            return value;
        }
        long earliest = loadBarriers.getOrDefault(thread, 0L);
        Long dependency = o == null ? null : deps.dependency(o, sources, loadSite);
        if (dependency != null) {
            earliest = Math.max(earliest, dependency);
        }
        // A read that doesn't say where its reference came from (a VarHandle's, an element's) may be through any reference: it
        // is no older than any read of the field before it, and none after it is older.
        boolean unknown = sources == null;
        String path = unknown ? own(field) : machine.program.sites.path(loadSite, field, sources);
        Map<String, Long> seen =
                floors.computeIfAbsent(thread, k -> new WeakIdentityMap<>()).computeIfAbsent(key, HashMap::new);
        long floor = Math.max(
                unknown ? seen.getOrDefault(field, 0L) : seen.getOrDefault(path, 0L), seen.getOrDefault(own(field), 0L));
        if (!scheduled) {
            saw(seen, field, path, h.get(h.size() - 1).time());
            loadedFrom(thread, h.get(h.size() - 1).time());
            deps.loaded(value, loadSite, clock);
            return value;
        }
        int oldest = h.size(); // The writes from here on are the ones it may return.
        while (oldest > 0
                && h.get(oldest - 1).time() >= floor
                && (oldest == h.size() || h.get(oldest).time() > earliest)) {
            oldest--;
        }
        Written chosen = h.get(h.size() - 1);
        if (h.size() - oldest > 1) {
            List<Written> candidates = h.subList(oldest, h.size()).reversed(); // Newest first.
            List<String> options = new ArrayList<>();
            for (Written w : candidates) {
                Object v = w.value();
                String shown = String.valueOf(
                        v == null || !AddressDependencies.carries(v)
                                ? v
                                : v.getClass().getSimpleName());
                options.add(options.isEmpty() ? "the latest, " + shown : "scheduled earlier, " + shown);
            }
            chosen = candidates.get(ctx.choose("the compiler's place for the read of " + location, options, 0.3));
        }
        chosenAt = chosen.time();
        loadedFrom(thread, chosenAt);
        saw(seen, field, path, chosen.time());
        deps.loaded(chosen.value(), loadSite, Math.max(earliest, chosen.time()));
        return chosen.value();
    }

    /** A thread's floors for an object, raised by a read by {@code path}: its own, and the field's of any path ({@code field}). */
    private void saw(Map<String, Long> seen, String field, String path, Long time) {
        seen.merge(path, time, Math::max);
        if (!path.equals(own(field))) {
            seen.merge(field, time, Math::max);
        }
    }

    /**
     * {@link Model#readUnseen}, for loads that C2 schedules: a copy's, whose code nobody sees inside, returned what memory
     * held. So no later load of those locations is older, by any path. One that finds a reference there gives it to the copy, and
     * nothing says which later loads go through that: none is from before the reference was written.
     */
    void readUnseen(Ctx ctx, Object o, String[] fields) {
        if (!machine.tso.on || !loadScheduling()) {
            return;
        }
        Map<String, List<Written>> known = histories.get(o);
        if (known == null) {
            return;
        }
        Map<String, Long> seen = floors.computeIfAbsent(ctx.id(), k -> new WeakIdentityMap<>())
                .computeIfAbsent(o, HashMap::new);
        Model.named(known, fields).forEach((field, writes) -> {
            if (!writes.isEmpty()) {
                Written latest = writes.get(writes.size() - 1);
                saw(seen, field, own(field), latest.time());
                if (AddressDependencies.carries(latest.value())) {
                    loadBarriers.merge(ctx.id(), latest.time(), Math::max);
                }
            }
        });
    }

    /** Whether C2 may put a read of a field declared volatile, in {@code site}'s code, ahead of the plain loads before it. */
    boolean volatileEarly(Ctx ctx, Site site) {
        return machine.tso.on
                && loadScheduling()
                && !machine.initialising(ctx)
                && compiled(site)
                && loadScheduling(site);
    }

    /** The thread's last compiler barrier for loads, on {@link #clock}: {@link #volatileRead}'s, asked before the read's own. */
    long lastLoadBarrier(Ctx ctx) {
        return loadBarriers.getOrDefault(ctx.id(), 0L);
    }

    /**
     * A read of a field declared volatile. C2 keeps what comes after it after it, but has nothing to hold it after the
     * plain loads before it, so it may go ahead of them: it returns what memory held at some time since the thread's
     * barrier before it ({@code barrier}). Later loads come after it, and after those plain loads too: C2 moves the read
     * up, not the barrier that follows it. No synchronisation action of the thread lies between (each is a barrier), so the
     * volatile accesses still have one order.
     */
    Object volatileRead(
            Ctx ctx, Object o, String field, Object value, int loadSite, int[] sources, String location, long barrier) {
        loadBarriers.put(ctx.id(), barrier);
        chosenAt = clock;
        Object seen = reordered(ctx, o, field, value, loadSite, sources, location, true);
        long[] latest = latestLoads.get(ctx.id());
        loadBarriers.put(ctx.id(), Math.max(Math.max(barrier, chosenAt), latest == null ? 0 : latest[0]));
        return seen;
    }

    /** When the write that {@link #reordered} last returned reached memory. */
    private long chosenAt;
    /** When the newest write that each thread's {@link #reordered} loads have returned reached memory. */
    private final Map<String, long[]> latestLoads = new HashMap<>();

    private void loadedFrom(String thread, long time) {
        long[] latest = latestLoads.get(thread);
        if (latest == null) {
            latestLoads.put(thread, new long[] {time});
        } else if (time > latest[0]) {
            latest[0] = time;
        }
    }

    // ---- under X86_64 with the compiler layer and load buffering: a plain load C2 schedules after later stores ----

    /**
     * A plain load returned a value before any thread wrote it (compilerPromise): C2 scheduled the load after the
     * thread's later independent stores, and another thread's write it then reads is still to come.
     */
    private static final class Promise {
        final String reader;
        final Object key;
        final String field;
        final String location;
        final Object value;
        /** Which of 64; one is used again only in a long run, where at worst a store waits that needn't. */
        final long bit;
        /** The run's steps so far when it was made. */
        final long madeAt;

        boolean kept;
        /** The sites of the thread's loads that returned it: an index may be computed from one ({@link Sites#makesIndex}). */
        final Set<Integer> loads = new HashSet<>();

        Promise(String reader, Object key, String field, String location, Object value, long bit, long madeAt) {
            this.reader = reader;
            this.key = key;
            this.field = field;
            this.location = location;
            this.value = value;
            this.bit = bit;
            this.madeAt = madeAt;
        }
    }

    /** No promise made: the read goes on as usual. */
    static final Object NO_PROMISE = new Object();
    /** The promises not kept yet, oldest first. */
    private final List<Promise> openPromises = new ArrayList<>();

    private int promisesMade;
    /** How many reads were offered one ({@link Promises#chance}). */
    private int promisesOffered;
    /** Each thread's stores held back by its promises (they derive from one, or go to its location), oldest first; null until one is. */
    private Map<String, List<Held>> held;
    /** A store held back, and the promises ({@link Promise#bit}) that what it stores derives from. */
    private record Held(Tso.Store store, long derives) {}

    /** What each thread's stores derive from: promise bits, through the loads that read promises. */
    private final Map<String, WriteDependencies<Long>> promiseDeps = new HashMap<>();
    /** Each thread's locations it has read where a promise could have been made: only the first read is offered one. */
    private final Map<String, Set<String>> promiseReads = new HashMap<>();
    /** Set by a plain field access just before its step: not a barrier, so a thread with a promise open goes on. */
    boolean plainStep;

    /** Whether any promise is open: a run that ends so is discarded. */
    boolean promisesOpen() {
        return !openPromises.isEmpty();
    }

    /**
     * The value of the promise the thread has open at field {@code f} of {@code o}, which the load at {@code loadSite} (-1:
     * none) returns, or {@link #NO_PROMISE}.
     */
    Object promised(Ctx ctx, Object o, Site f, int loadSite) {
        Promise open = openPromises.isEmpty() ? null : promiseAt(ctx.id(), o, machine.program.sites.key(f));
        if (open == null) {
            return NO_PROMISE;
        }
        promiseDeps(ctx.id()).loaded(loadSite, open.bit); // As the first read's.
        open.loads.add(loadSite);
        return open.value;
    }

    /**
     * The newest of the thread's held stores to field {@code f} of {@code o}, which the load at {@code loadSite} (-1: none)
     * returns, or {@link Tso#NOT_BUFFERED}.
     */
    Object held(Ctx ctx, Object o, Site f, int loadSite) {
        List<Held> mine = held == null ? null : held.get(ctx.id());
        if (mine != null) {
            for (int i = mine.size() - 1; i >= 0; i--) {
                Tso.Store s = mine.get(i).store();
                if (s.index() < 0
                        && s.site().name().equals(f.name())
                        && s.site().owner().equals(f.owner())
                        && s.object() == o) {
                    promiseDeps(ctx.id()).loaded(loadSite, mine.get(i).derives()); // The value is what the store's was.
                    return s.value();
                }
            }
        }
        return Tso.NOT_BUFFERED;
    }

    /** The promise {@code thread} has open at a field of {@code o}, or null. */
    private Promise promiseAt(String thread, Object o, String field) {
        Object key = o == null ? STATICS : o;
        for (Promise p : openPromises) {
            if (p.reader.equals(thread) && p.key == key && p.field.equals(field)) {
                return p;
            }
        }
        return null;
    }

    /**
     * Load buffering as C2 makes it on x86 (a jcstress-style probe of LB on HotSpot 21, x86_64, gives {@code 1 1}
     * with either actor compiled by C2, never with both interpreted or C1): a plain load may be scheduled after the
     * thread's later stores that don't depend on it, so it may read a write another thread makes after those stores.
     * Here, a plain read may be promised a constant some store of the program writes to the field (a choice); the
     * thread goes on, holding back the stores that derive from the read ({@link WriteDependencies}) or go to its
     * location, and waits at its next barrier (anything but a plain access) until another thread's store of that
     * value reaches memory there. A run where none does is discarded. One promise open per thread.
     */
    Object promise(Ctx ctx, Object o, Site site, int loadSite, Object now, String location) {
        if (!machine.tso.on || loadSite < 0 || site.isFinal() || machine.initialising(ctx) || !loadBuffering(site)) {
            return NO_PROMISE;
        }
        for (Promise p : openPromises) {
            if (p.reader.equals(ctx.id())) {
                return NO_PROMISE;
            }
        }
        if (!mayPromise(ctx, location)) {
            return NO_PROMISE;
        }
        String field = machine.program.sites.key(site);
        List<Object> constants =
                new ArrayList<>(machine.program.sites.constants(field, machine.loadedClasses::contains));
        constants.removeIf(c -> Atomics.same(c, now));
        if (constants.isEmpty()) {
            return NO_PROMISE;
        }
        int chosen = Promises.choose(ctx, location, constants, promisesOffered++);
        if (chosen == 0) {
            return NO_PROMISE;
        }
        Promise p = new Promise(
                ctx.id(),
                o == null ? STATICS : o,
                field,
                location,
                constants.get(chosen - 1),
                1L << (promisesMade++ & 63),
                machine.engine().steps());
        p.loads.add(loadSite);
        openPromises.add(p);
        promiseDeps(ctx.id()).loaded(loadSite, p.bit);
        return p.value;
    }

    /**
     * With the compiler layer (under X86_64, and ARM64's promises), only a thread's first read of a
     * location may be promised, and only while another thread is running to make the write: what a load scheduled
     * late adds is one read ahead of the stores after it, and a loop's later reads (a spin, a count) would each be one
     * more choice, nearly all discarded. On the strong side.
     */
    boolean mayPromise(Ctx ctx, String location) {
        if (!promiseReads.computeIfAbsent(ctx.id(), k -> new HashSet<>()).add(location)) {
            return false;
        }
        for (Ctx c : machine.threads.ctxOf.values()) {
            if (c != ctx && !ctx.ended(c)) {
                return true;
            }
        }
        return false;
    }

    private WriteDependencies<Long> promiseDeps(String thread) {
        return promiseDeps.computeIfAbsent(
                thread, k -> new WriteDependencies<>(machine.program.sites, 0L, (a, b) -> a | b));
    }

    /** The bits of {@code thread}'s open promises. */
    private long openBits(String thread) {
        long bits = 0;
        for (Promise p : openPromises) {
            if (p.reader.equals(thread)) {
                bits |= p.bit;
            }
        }
        return bits;
    }

    /**
     * A plain store the thread makes while a promise of its is open: held back if it derives from a promised read,
     * goes where one was promised, or follows a held store to its location (one location's stores stay in order).
     */
    boolean holds(Ctx ctx, Tso.Store store) {
        List<Held> mine = held == null ? null : held.get(ctx.id());
        if (openPromises.isEmpty() && mine == null) {
            return false;
        }
        boolean hold = false;
        long open = openBits(ctx.id());
        long derives = 0;
        if (open != 0) {
            derives = promiseDeps(ctx.id()).before(store.site().id()) & open;
            hold = derives != 0
                    || promiseAt(ctx.id(), store.object(), machine.program.sites.key(store.site())) != null;
        }
        if (!hold && mine != null) {
            for (Held h : mine) {
                Tso.Store s = h.store();
                hold |= s.object() == store.object()
                        && s.index() == store.index()
                        // The field, whichever of the program's stores to it each is.
                        && s.site().name().equals(store.site().name())
                        && s.site().owner().equals(store.site().owner());
            }
        }
        if (hold) {
            if (held == null) {
                held = new HashMap<>();
            }
            held.computeIfAbsent(ctx.id(), k -> new ArrayList<>()).add(new Held(store, derives));
        }
        return hold;
    }

    /** Whether the thread still has a promise open (its held stores wait for it). */
    private boolean heldBack(Ctx ctx) {
        return openBits(ctx.id()) != 0;
    }

    /** A store of {@code thread}'s reached memory at a field of {@code o}: the promises of that value there are kept. */
    void keep(String thread, Object o, String field, Object value) {
        Object key = o == null ? STATICS : o;
        for (var it = openPromises.iterator(); it.hasNext(); ) {
            Promise p = it.next();
            if (p.key == key && p.field.equals(field) && !p.reader.equals(thread) && Atomics.same(p.value, value)) {
                p.kept = true;
                it.remove();
                // The load ran now: the reader's later loads there are no older than this write.
                floors.computeIfAbsent(p.reader, k -> new WeakIdentityMap<>())
                        .computeIfAbsent(key, HashMap::new)
                        .merge(own(field), clock, Math::max);
                loadedFrom(p.reader, clock);
                // And so an element whose index it gave, which hasn't been read yet, is no older either.
                for (int load : p.loads) {
                    loadTimes(p.reader).loaded(value, load, clock);
                }
            }
        }
    }

    /** At a barrier: the thread waits for its promises to be kept, then lets its held stores into its buffer. */
    void settlePromises(Ctx ctx) {
        if ((held == null && openPromises.isEmpty()) || machine.initialising(ctx) || Engine.current() != ctx) {
            return;
        }
        awaitPromises(ctx);
        flushHeld(ctx);
    }

    private void awaitPromises(Ctx ctx) {
        for (Promise p : new ArrayList<>(openPromises)) {
            if (p.reader.equals(ctx.id())) {
                Engine.Spi engine = machine.engine();
                ctx.await(
                        Op.use("the write promised at", p.location),
                        () -> p.kept || engine.steps() - p.madeAt > Promises.PATIENCE,
                        Engine.NEVER);
                if (!p.kept) {
                    engine.fail(Outcome.Kind.PRUNED, null);
                }
            }
        }
    }

    /** The thread's held stores go into its buffer, in order: a step of its own, as each store is. */
    private void flushHeld(Ctx ctx) {
        List<Held> mine = held == null ? null : held.remove(ctx.id());
        if (mine == null) {
            return;
        }
        if (held.isEmpty()) {
            held = null;
        }
        Op op = Op.change("held stores", mine.get(0).store().location()).changing(machine.tso.buffer(ctx).queue);
        for (Held h : mine) {
            op = op.changing(h.store().location());
        }
        ctx.step(reachingMemory(op));
        for (Held h : mine) {
            machine.tso.buffered(ctx, h.store(), true);
        }
    }
}

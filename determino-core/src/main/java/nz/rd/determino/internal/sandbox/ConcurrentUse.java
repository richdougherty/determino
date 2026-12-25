package nz.rd.determino.internal.sandbox;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.internal.host.HostUnsafe;
import nz.rd.determino.internal.jdk.JdkClasses;
import nz.rd.determino.internal.sandbox.Jmm.Clock;

/**
 * The concurrent-use check of a NOT_THREAD_SAFE class ({@code Treatment.useChecked}): a class that isn't thread-safe, whose
 * code isn't stepped, so that each call into it is atomic and sees the latest state, and a program sharing one without
 * a lock looks correct. Two calls into one object of such a class from the program, by two threads with no
 * happens-before between them, at least one of which may change the object, end the run ({@code CONCURRENT_USE}),
 * naming the object, its class, the threads and where each call was made.
 *
 * <p>Happens-before is the program's synchronisation as the machine sees it, under every memory model, kept here as
 * vector clocks (as the JMM's {@link Jmm} keeps its own): monitors, volatile and atomic accesses (a read acquires, a
 * write releases, a read-modify-write both), {@code Thread.start} and {@code join}, parking, interrupts, class
 * initialisation, the freeze of an object's final fields (a read of one acquires it), fences, and calls into JDK code
 * that may synchronise ({@link JdkSync}: one object all of them share, as for the models). The edges are those the
 * models have, or more (a fence, an unpark): a missing edge would be a false report, an extra one only a missed race.
 *
 * <p>The object a use is of is the receiver's owner: an iterator's or a view's collection (its outer instance, or
 * a sublist's or submap's backing map), so that a thread iterating races with one adding; a wrapper's
 * ({@code Collections.newSetFromMap}, an unmodifiable or checked one) the object it wraps, so that a set over a
 * ConcurrentHashMap is as thread-safe as the map, and one over a HashMap as checked. A use whose owner isn't checked
 * (thread-safe, the host's, the program's own) is none. An object of a program's class that extends ArrayList, say, is
 * used by each call that runs code it inherits: the methods it overrides are stepped, with whatever locks they take. Which calls may change
 * an object goes by the method's name ({@link #CHANGES}): the NOT_THREAD_SAFE classes are java.util's, and their contracts
 * say which methods modify them. Bytecode would say more but not better: a {@code keySet()} caches its view in a
 * field. An access-ordered {@code LinkedHashMap}'s {@code get} is one ({@link #movesWhatItGets}), and a {@code WeakHashMap}'s
 * ({@link #EXPUNGES}). An iterator is used itself
 * too: its {@code next} moves it ({@link #MOVES}).
 *
 * <p>A class that the scenario has EXPLORED isn't checked: each use of one of its objects, told as above, is a step on the
 * object ({@link #explored}). With no class REPORTED ({@code concurrentUse(**)=EXPLORED}) no clocks are kept.
 */
final class ConcurrentUse {
    private final Machine machine;
    /** Whether the run's program checks the concurrent use of NOT_THREAD_SAFE classes ({@code Program.usesChecked}). */
    final boolean on;

    ConcurrentUse(Machine machine, boolean on) {
        this.machine = machine;
        this.on = on;
        this.builders = machine.program.view("java/lang/StringBuilder");
        this.matchers = machine.program.view("java/util/regex/Matcher");
    }

    /**
     * The methods of java.util's collections, iterators and builders that may change the object (the JDK's
     * "structural modification", and setting a value): every other only reads it.
     */
    static final Set<String> CHANGES = Set.of(
            "add",
            "addAll",
            "addFirst",
            "addLast",
            "offer",
            "offerFirst",
            "offerLast",
            "push",
            "pop",
            "poll",
            "pollFirst",
            "pollLast",
            "pollFirstEntry",
            "pollLastEntry",
            "remove",
            "removeAll",
            "removeIf",
            "removeFirst",
            "removeLast",
            "removeFirstOccurrence",
            "removeLastOccurrence",
            "retainAll",
            "clear",
            "set",
            "setValue",
            "put",
            "putAll",
            "putIfAbsent",
            "putFirst",
            "putLast",
            "compute",
            "computeIfAbsent",
            "computeIfPresent",
            "merge",
            "replace",
            "replaceAll",
            "sort",
            "trimToSize",
            "ensureCapacity",
            "and",
            "or",
            "xor",
            "andNot",
            "flip",
            "append",
            "appendCodePoint",
            "insert",
            "repeat",
            "delete",
            "deleteCharAt",
            "setCharAt",
            "setLength",
            "reverse",
            "setEmptyValue",
            "nextToken",
            "accept",
            "combine");

    /**
     * The views and wrappers that hold their owner in a field of their own, not as an outer instance: by the JDK
     * class's name, the field. A class extending one of these (an unmodifiable list, a checked sorted map) holds its
     * owner in the same field.
     */
    private static final Map<String, String> OWNER_FIELDS = Map.ofEntries(
            Map.entry("java.util.ArrayList$SubList", "root"),
            Map.entry("java.util.AbstractList$SubList", "root"),
            Map.entry("java.util.TreeMap$NavigableSubMap", "m"),
            Map.entry("java.util.TreeMap$KeySet", "m"),
            Map.entry("java.util.Collections$SetFromMap", "m"),
            Map.entry("java.util.Collections$UnmodifiableCollection", "c"),
            Map.entry("java.util.Collections$UnmodifiableMap", "m"),
            Map.entry("java.util.Collections$CheckedCollection", "c"),
            Map.entry("java.util.Collections$CheckedMap", "m"),
            Map.entry("java.util.Collections$CheckedMap$CheckedEntrySet", "s"),
            Map.entry("java.util.Collections$AsLIFOQueue", "q"),
            Map.entry("java.util.ReverseOrderDequeView", "base"),
            Map.entry("java.util.ReverseOrderListView", "base"),
            Map.entry("java.util.ReverseOrderSortedMapView", "base"),
            Map.entry("java.util.ReverseOrderSortedSetView", "base"));

    /** A thread's clock, and its own place in every clock. */
    private static final class ThreadClock {
        final int index;
        final Clock clock;
        /** What was released to the locations it has read without acquiring: an acquiring fence after such a read acquires it. */
        Clock seen;
        /** Its clock at its last releasing fence, which any write after the fence passes on; null if it has made none. */
        Clock fenced;

        ThreadClock(int index, Clock clock) {
            this.index = index;
            this.clock = clock;
        }
    }

    /**
     * One call: by which thread, at what point of its clock, into which method, from where; and if that is the JDK's code,
     * the program's place that the JDK's was called from, or null.
     */
    private record Use(int thread, int at, String threadName, String call, int site, StackWalker.StackFrame from) {}

    /**
     * How many of a run's uses from the JDK's code have the program's place found: each looks at the stack, and a program
     * may hash a great many lists.
     */
    private static final int PLACES = 10_000;

    private int placesFound;

    /** The program's place that the JDK's code at {@code site} was called from; null if it is the program's own. */
    private StackWalker.StackFrame callerOf(int site) {
        String code = machine.site(site).code();
        if (code == null || !nz.rd.determino.internal.scope.Scope.isJdk(code) || placesFound == PLACES) {
            return null;
        }
        placesFound++;
        return Walks.walk(frames -> frames.filter(
                        f -> f.getLineNumber() > 0 && programClass(f.getDeclaringClass()))
                .findFirst()
                .orElse(null));
    }

    /** An object's last change since which, per thread, its last read. */
    private static final class Uses {
        Use change;
        final List<Use> reads = new ArrayList<>();
        /** What a search is told of a use that reads the object, and one that changes it: by who first used it, as an object's name is. */
        Op read, changes;
    }

    /** How many objects of each class each thread was the first to use, as a search is told. */
    private final Map<String, Integer> told = new HashMap<>();

    /** Tells the search of the use, which is no step: two runs that differ in the order of two uses may report differently. */
    private void tell(Ctx ctx, Uses u, Object used, boolean changes) {
        if (threads.size() > 1 && machine.engine().asksUses()) {
            if (u.read == null) {
                String key = used.getClass().getName() + "@" + ctx.id();
                String name = "use of " + key + "#" + told.merge(key, 1, Integer::sum);
                u.read = Op.use("use", name);
                u.changes = Op.change("use", name);
            }
            machine.engine().uses(changes ? u.changes : u.read);
        }
    }

    private final Map<String, ThreadClock> threads = new HashMap<>();
    /** Monitors, threads and other objects, by identity: a program's own equals or hashCode isn't run here. */
    private final WeakIdentityMap<Clock> syncs = new WeakIdentityMap<>();
    /** Volatile and atomic locations, by the name their steps give them. */
    private final Map<String, Clock> locations = new HashMap<>();

    private final WeakIdentityMap<Clock> freezes = new WeakIdentityMap<>();
    private final WeakIdentityMap<Uses> uses = new WeakIdentityMap<>();

    private ThreadClock thread(Ctx ctx) {
        ThreadClock known = threads.get(ctx.id()); // Nearly always: with no lambda made to look.
        return known != null ? known : threads.computeIfAbsent(ctx.id(), id -> started(new Clock()));
    }

    private ThreadClock started(Clock clock) {
        ThreadClock t = new ThreadClock(threads.size(), clock);
        clock.tick(t.index);
        return t;
    }

    /** {@code Thread.start}: everything the parent has done happens before the child. */
    void started(Ctx parent, Ctx child) {
        if (on) {
            ThreadClock p = thread(parent);
            threads.put(child.id(), started(p.clock.copy()));
            p.clock.tick(p.index);
        }
    }

    /** A join that returned, or an {@code isAlive} that said no: the thread's end is seen. */
    void joined(Ctx joiner, Ctx ended) {
        if (on) {
            thread(joiner).clock.join(thread(ended).clock);
        }
    }

    /** Leaving a monitor, or anything else that publishes through {@code sync}. */
    void release(Ctx ctx, Object sync) {
        if (on) {
            ThreadClock t = thread(ctx);
            syncs.computeIfAbsent(sync, Clock::new).join(t.clock);
            t.clock.tick(t.index);
        }
    }

    void acquire(Ctx ctx, Object sync) {
        Clock c = on ? syncs.get(sync) : null;
        if (c != null) {
            thread(ctx).clock.join(c);
        }
    }

    private <K> void release(Ctx ctx, Map<K, Clock> clocks, K sync) {
        if (on) {
            ThreadClock t = thread(ctx);
            clocks.computeIfAbsent(sync, k -> new Clock()).join(t.clock);
            t.clock.tick(t.index);
        }
    }

    private <K> void acquire(Ctx ctx, Map<K, Clock> clocks, K sync) {
        if (on) {
            Clock c = clocks.get(sync);
            if (c != null) {
                thread(ctx).clock.join(c);
            }
        }
    }

    /**
     * An access to {@code location} (as its step names it) in {@code mode}, after its step: a read, a write, or both (a
     * read-modify-write that wrote; a compare-and-set that failed is a read). An acquiring or volatile read acquires, a
     * releasing or volatile write releases. An opaque access orders nothing, but with a fence. A plain read isn't told of.
     */
    void access(Ctx ctx, String location, Jmm.Mode mode, boolean reads, boolean writes) {
        if (!on) {
            return;
        }
        if (reads) {
            if (mode == Jmm.Mode.VOLATILE || mode == Jmm.Mode.ACQUIRE) {
                acquire(ctx, locations, location);
            } else if (mode != Jmm.Mode.PLAIN) {
                Clock c = locations.get(location);
                if (c != null) {
                    ThreadClock t = thread(ctx);
                    if (t.seen == null) {
                        t.seen = new Clock();
                    }
                    t.seen.join(c);
                }
            }
        }
        if (writes) {
            if (mode == Jmm.Mode.VOLATILE || mode == Jmm.Mode.RELEASE) {
                release(ctx, locations, location);
            } else if (fences) {
                Clock c = thread(ctx).fenced;
                if (c != null) {
                    locations.computeIfAbsent(location, k -> new Clock()).join(c);
                }
            }
        }
    }

    /** Whether the run has made a releasing fence. */
    private boolean fences;

    /** Where every fence orders with every other: more than each does, so never a false report. */
    private static final Object FENCES = new Object();

    /** A fence: one that acquires, that releases, or that does both. */
    void fence(Ctx ctx, boolean acquires, boolean releases) {
        if (!on) {
            return;
        }
        ThreadClock t = thread(ctx);
        if (acquires) {
            if (t.seen != null) {
                t.clock.join(t.seen);
            }
            acquire(ctx, FENCES);
        }
        if (releases) {
            fences = true;
            t.fenced = t.clock.copy();
            release(ctx, FENCES);
        }
    }

    /** The end of a constructor of {@code o}'s: what a read of its final fields sees happened before it. */
    void freeze(Ctx ctx, Object o) {
        if (on && o != null) {
            ThreadClock t = thread(ctx);
            freezes.computeIfAbsent(o, Clock::new).join(t.clock);
            t.clock.tick(t.index);
        }
    }

    /** A read of one of {@code o}'s final fields. */
    void finalRead(Ctx ctx, Object o) {
        if (on && o != null) {
            Clock c = freezes.get(o);
            if (c != null) {
                thread(ctx).clock.join(c);
            }
        }
    }

    /**
     * The program calls {@code method} (name and descriptor) on {@code receiver}, an object of the JDK class
     * {@code jdkClass}'s copy, at {@code site}: a use of its owner, which ends the run if another thread's use of it
     * doesn't happen before this one and either may change it.
     */
    void called(Ctx ctx, Object receiver, String jdkClass, String method, int site) {
        String name = method.substring(0, method.indexOf('('));
        use(ctx, receiver, jdkClass, name, CHANGES.contains(name), site);
    }

    /**
     * The program gives {@code argument} to a method of {@code jdkClass}'s that goes through it, or that
     * {@code changes} it ({@code Collections.sort}): a use of its owner, as if the program had called a method of its own.
     */
    void given(Ctx ctx, Object argument, String jdkClass, String name, boolean changes, int site) {
        use(ctx, argument, jdkClass, name, changes, site);
    }

    /**
     * The methods that move an iterator on: a change of the iterator, though its collection is only read. Two threads that
     * share one race on where it is.
     */
    private static final Set<String> MOVES = Set.of(
            "next",
            "nextInt",
            "nextLong",
            "nextDouble",
            "previous",
            "nextElement",
            "forEachRemaining",
            "remove",
            "add",
            "tryAdvance",
            "trySplit");

    /** A Matcher's methods that don't change it: every other goes on to another match, or changes how it matches. */
    private static final Set<String> MATCHERS_READS = Set.of(
            "end",
            "group",
            "groupCount",
            "hasAnchoringBounds",
            "hasMatch",
            "hasTransparentBounds",
            "hitEnd",
            "namedGroups",
            "pattern",
            "regionEnd",
            "regionStart",
            "requireEnd",
            "start",
            "toMatchResult",
            "toString",
            "getClass",
            "hashCode",
            "equals");

    /** Whether {@code o} is of a class left outside whose use is seen all the same ({@link OutsideUses#CLASSES}). */
    static boolean isOutside(Object o) {
        return o instanceof StringBuilder || o instanceof java.util.regex.Matcher || OutsideUses.of(o) != null;
    }

    /** How this program treats each of those classes. */
    private final ClassView builders, matchers;

    /** The one of them last used, and its uses: a builder is appended to many times in a row. */
    private Object lastOutside;

    private Uses lastOutsidesUses;

    /**
     * A call of {@code name} on {@code o}, a builder, a date format... ({@link #isOutside}): a use of it, as {@link #called}'s
     * is. None if it is of a class of the program's own that extends one.
     */
    void outside(Ctx ctx, Object o, String name, int site) {
        String kind = OutsideUses.of(o);
        if (kind != null) {
            ClassView view = machine.program.view(kind);
            outside(ctx, o, kind.replace('/', '.'), name, OutsideUses.changes(kind, name), view, site);
            return;
        }
        if (!isOutside(o)) {
            return;
        }
        boolean builder = o instanceof StringBuilder;
        boolean changes = builder ? CHANGES.contains(name) : !MATCHERS_READS.contains(name);
        if (builder && (name.equals("getClass") || name.equals("hashCode") || name.equals("equals"))) {
            return; // Of the object, not of its text.
        }
        String jdkClass = builder ? "java.lang.StringBuilder" : "java.util.regex.Matcher";
        outside(ctx, o, jdkClass, name, changes, builder ? builders : matchers, site);
    }

    private void outside(Ctx ctx, Object o, String jdkClass, String name, boolean changes, ClassView view, int site) {
        if (view.useExplored()) {
            explored(ctx, o, jdkClass, name, changes, site);
        } else if (on && view.useChecked() && threads.size() > 1) { // What the first thread does alone happens before all that others do.
            if (lastOutside != o) {
                lastOutsidesUses = uses.computeIfAbsent(o, Uses::new);
                lastOutside = o;
            }
            used(ctx, o, o, lastOutsidesUses, jdkClass, name, changes, site);
        }
    }

    /**
     * Whether the last use of a builder or a matcher was {@code ctx}'s changing {@code o}, with nothing published since:
     * whatever races with this use then races with that one, so this needn't be kept. Not in a search that is told of each.
     */
    boolean changedJustNow(Ctx ctx, Object o) {
        if (o != lastOutside || machine.engine().asksUses()) {
            return false;
        }
        Use change = lastOutsidesUses.change;
        ThreadClock t = thread(ctx);
        return change != null
                && change.thread == t.index
                && change.at == t.clock.get(t.index)
                && lastOutsidesUses.reads.isEmpty();
    }

    /**
     * Whether objects of {@code c} are iterators of the JDK's over something that needs no check itself (an immutable list, an
     * array): the iterator does, as its {@code next} moves it. Not java.util.concurrent's.
     */
    static boolean iteratesAlone(Class<?> c) {
        return ITERATES_ALONE.get(c);
    }

    private static final ClassValue<Boolean> ITERATES_ALONE = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> c) {
            String n = c.getName();
            return (JdkClasses.isJdk(c) || Program.isCopy(c))
                    && n.startsWith("java.util.")
                    && !n.startsWith("java.util.concurrent.")
                    && ITERATES.get(c)
                    && OWNER.get(c) == null;
        }
    };

    /** The iterator last used, and its uses: nearly every use of one is its loop's next. */
    private Object cursor;

    private Uses cursorsUses;

    /** The field by which a wrapper of {@code Collections.synchronizedList}'s kind holds what it wraps. */
    private static final ClassValue<Field> SYNCHRONIZED_OVER = new ClassValue<>() {
        @Override
        protected Field computeValue(Class<?> c) {
            return declared(c, Map.of(
                    "java.util.Collections$SynchronizedCollection", "c", "java.util.Collections$SynchronizedMap", "m"));
        }
    };

    /** A call of {@code method} on a wrapper of {@code inner} by {@code thread}, which is about to take the wrapper's lock. */
    private record Wrapped(Ctx thread, Object inner, String method, int site) {}

    private Wrapped wrapped;

    /**
     * The program calls {@code method} on {@code receiver}. If that is a wrapper that locks for each call, the call is a use of
     * what it wraps once it has the lock ({@link #locked}), which races with one by a thread that doesn't take it:
     * {@code for (x : synchronizedList)}, whose iterator is the list's own.
     */
    void callsWrapper(Ctx ctx, Object receiver, String method, int site) {
        Object inner = on ? in(SYNCHRONIZED_OVER.get(receiver.getClass()), receiver) : null;
        wrapped = inner == null || method.startsWith("iterator(") || method.startsWith("listIterator(")
                        || method.startsWith("spliterator(") || method.startsWith("stream(") || method.startsWith("parallelStream(")
                ? null // Not a wrapper; or one of the methods that take no lock.
                : new Wrapped(ctx, inner, method, site);
    }

    /** {@code ctx} has taken a lock in the JDK's code: the wrapper's, if it has just called one. */
    void locked(Ctx ctx) {
        Wrapped w = wrapped;
        if (w == null || w.thread() != ctx) {
            return;
        }
        wrapped = null;
        Class<?> c = owner(w.inner()).getClass();
        if (JdkCallsRt.useChecked(c) || JdkCallsRt.inheritsChecked(c)) { // Else the wrapper's call is a step that may touch it.
            called(ctx, w.inner(), JdkCallsRt.jdkClass(w.inner().getClass()), w.method(), w.site());
        }
    }

    /** The methods that call the program's code for each element, and go on with the collection after each time. */
    private static final Set<String> TRAVERSE = Set.of("forEach", "forEachRemaining", "removeIf", "replaceAll", "sort");

    /** A call of one of those, until it returns. */
    static final class Traversal {
        /** The monitor the call holds, for {@link JdkCallsRt#jdkUnlock}; null if none. */
        Object lock;

        private final Object receiver;
        private final String method;
        private final int site;
        /** What it touches after each step of the program's code, where uses are steps; null if nothing. */
        private final Op touches;

        private final Traversal outer;

        private Traversal(Object receiver, String method, int site, Op touches, Traversal outer) {
            this.receiver = receiver;
            this.method = method;
            this.site = site;
            this.touches = touches;
            this.outer = outer;
        }
    }

    /** The traversals that each thread is in, the innermost first; not one whose use is checked, as its end is enough. */
    private final Map<Ctx, Traversal> traversals = new HashMap<>();

    /** The program calls {@code method} on {@code receiver}: a traversal, if it is one that is seen; else null. */
    Traversal traverses(Ctx ctx, Object receiver, String method, int site) {
        if (RUN_UNSEEN.get(receiver.getClass()) && method.contains("/util/function/")) {
            Traversal t = new Traversal(receiver, method, site, null, traversals.get(ctx));
            traversals.put(ctx, t);
            return t;
        }
        String name = method.substring(0, method.indexOf('('));
        if (!TRAVERSE.contains(name)) {
            return null;
        }
        Object owner = ownerOrSet(receiver, name);
        if (JdkCallsRt.useExplored(owner.getClass()) || JdkCallsRt.inheritsExplored(owner.getClass())) {
            Object target = machine.names.name(ctx, owner);
            Traversal t = new Traversal(
                    receiver, method, site, CHANGES.contains(name) ? Op.change(name, target) : Op.use(name, target), traversals.get(ctx));
            traversals.put(ctx, t);
            return t;
        }
        return on && (JdkCallsRt.useChecked(owner.getClass()) || JdkCallsRt.inheritsChecked(owner.getClass()))
                ? new Traversal(receiver, method, site, null, null)
                : null;
    }

    /** After a step of {@code ctx}'s: if the JDK's code called what took it, that goes on with its collection. */
    void stepped(Ctx ctx) {
        if (!traversals.isEmpty()) {
            for (Traversal t = traversals.get(ctx); t != null; t = t.outer) {
                if (t.touches != null) {
                    machine.engine().unseen(t.touches);
                } else {
                    machine.jdkSync.resumed(ctx);
                }
            }
        }
    }

    /**
     * Concurrent collections and streams whose code isn't stepped inside: given the program's code to call for each element,
     * they go on to elements that other threads add meanwhile, and what those threads did before is seen then
     * ({@link JdkSync#resumed}). Not CompletableFuture, whose code runs on what it had when it was called.
     */
    private static final ClassValue<Boolean> RUN_UNSEEN = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> c) {
            Class<?> k = c;
            while (!JdkClasses.isJdk(k) && !Program.isCopy(k)) {
                k = k.getSuperclass();
            }
            String name = JdkCallsRt.jdkClass(k);
            return (name.startsWith("java.util.concurrent.") && !name.startsWith("java.util.concurrent.CompletableFuture")
                            || name.startsWith("java.util.stream."))
                    && !(Program.view(c) instanceof ClassView v && v.steppedInside());
        }
    };

    /**
     * A traversal has returned, or thrown. It used the collection till now: a change that waited for the program's code in it
     * came after its start, but races with its end.
     */
    void traversed(Ctx ctx, Traversal t) {
        if (machine.engine().over()) {
            return;
        }
        if (traversals.get(ctx) == t) {
            if (t.outer == null) {
                traversals.remove(ctx);
            } else {
                traversals.put(ctx, t.outer);
            }
        } else {
            called(ctx, t.receiver, JdkCallsRt.jdkClass(t.receiver.getClass()), t.method, t.site);
        }
    }

    /** The sets that keep their elements in a map of their own, and the field that holds it. */
    private static final ClassValue<Field> SETS_MAP = new ClassValue<>() {
        @Override
        protected Field computeValue(Class<?> c) {
            return declared(c, Map.of("java.util.HashSet", "map", "java.util.TreeSet", "m"));
        }
    };

    /** The methods by which such a set hands out an object that is its map's: an iterator, or a set over a part of it. */
    private static final Set<String> HANDS_OUT = Set.of(
            "iterator", "descendingIterator", "spliterator", "descendingSet", "headSet", "subSet", "tailSet");

    /** The set that keeps its elements in each map, from when it first hands out an object of the map's. */
    private final WeakIdentityMap<Object> setOver = new WeakIdentityMap<>();

    private boolean setsHandOut;

    /** {@link #owner}; and where that is the map inside a set, or a set over part of another, the set itself. */
    private Object ownerOrSet(Object receiver, String name) {
        Object owner = owner(receiver);
        Field its = SETS_MAP.get(owner.getClass());
        if (its != null && (setsHandOut || HANDS_OUT.contains(name))) {
            Object map = in(its, owner);
            if (map != null) {
                setsHandOut = true;
                return setOver.computeIfAbsent(owner(map), () -> owner);
            }
        } else if (setsHandOut && owner != receiver) { // Only by what a set handed out does the program reach its map.
            Object set = setOver.get(owner);
            return set == null ? owner : set;
        }
        return owner;
    }

    /** The field {@code fields} names for {@code c}'s copy, or the nearest of its superclasses' that has one; null if none. */
    private static Field declared(Class<?> c, Map<String, String> fields) {
        for (Class<?> k = c; k != null && !JdkClasses.isJdk(k); k = k.getSuperclass()) {
            String field = Program.isCopy(k)
                    ? fields.get(Program.definedName(k).substring(Program.SURROGATE_BINARY.length()))
                    : null;
            if (field != null) {
                try {
                    Field f = k.getDeclaredField(field);
                    f.setAccessible(true);
                    return f;
                } catch (NoSuchFieldException e) {
                    return null; // Another JDK's.
                }
            }
        }
        return null;
    }

    private static Object in(Field f, Object o) {
        try {
            return f == null ? null : f.get(o);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    private void use(Ctx ctx, Object receiver, String jdkClass, String name, boolean changes, int site) {
        Object owner = ownerOrSet(receiver, name);
        if (owner != receiver && ITERATES.get(receiver.getClass())) {
            boolean moves = MOVES.contains(name);
            if (JdkCallsRt.useExplored(owner.getClass()) || JdkCallsRt.inheritsExplored(owner.getClass())) {
                explored(ctx, receiver, jdkClass, name, moves, site);
            } else if (on
                    && threads.size() > 1 // What the first thread does alone happens before all that others do.
                    && (JdkCallsRt.useChecked(owner.getClass()) || JdkCallsRt.inheritsChecked(owner.getClass()))) {
                if (cursor != receiver) {
                    cursorsUses = uses.computeIfAbsent(receiver, Uses::new);
                    cursor = receiver;
                }
                used(ctx, receiver, owner, cursorsUses, jdkClass, name, moves, site);
            }
        }
        changes |= owner == receiver && ITERATES.get(receiver.getClass()) && MOVES.contains(name);
        changes |= owner == receiver && (name.equals("get") || name.equals("getOrDefault")) && movesWhatItGets(owner);
        changes |= EXPUNGES.contains(name) && WEAK.get(owner.getClass());
        if (JdkCallsRt.useExplored(owner.getClass()) || JdkCallsRt.inheritsExplored(owner.getClass())) {
            explored(ctx, owner, jdkClass, name, changes, site);
            return;
        }
        if (!on) {
            return;
        }
        boolean inherited = JdkCallsRt.inheritsChecked(owner.getClass());
        if (owner != receiver && !JdkCallsRt.useChecked(owner.getClass()) && !inherited
                || CHANGELESS.get(owner.getClass())) {
            return;
        }
        // A program class's methods (treated NOT_THREAD_SAFE) have no contract here that says which read only: each may
        // change the object.
        changes |= programClass(owner.getClass()) && !inherited;
        used(ctx, owner, owner, uses.computeIfAbsent(owner, Uses::new), jdkClass, name, changes, site);
    }

    /** A use of {@code used}, a collection ({@code owner}, itself) or an iterator of it: reported if it races with one of {@code u}. */
    private void used(
            Ctx ctx, Object used, Object owner, Uses u, String jdkClass, String name, boolean changes, int site) {
        ThreadClock t = thread(ctx);
        tell(ctx, u, used, changes);
        String call = jdkClass.substring(jdkClass.lastIndexOf('.') + 1) + "." + name;
        Use now = new Use(t.index, t.clock.get(t.index), ctx.name(), call, site, callerOf(site));
        if (u.change != null && concurrent(u.change, t)) {
            report(ctx, used, owner, u.change, now);
        }
        if (changes) {
            for (Use r : u.reads) {
                if (concurrent(r, t)) {
                    report(ctx, used, owner, r, now);
                }
            }
            u.reads.clear();
            u.change = now;
        } else {
            u.reads.removeIf(r -> r.thread == t.index);
            u.reads.add(now);
        }
    }

    /**
     * A use that isn't checked: a step on the object, so that a search tries the other threads' uses on either side of it.
     * The call's code, unseen, then writes memory as it is, so the thread's own stores go there before a change.
     */
    private void explored(Ctx ctx, Object owner, String jdkClass, String name, boolean changes, int site) {
        if (CHANGELESS.get(owner.getClass()) || machine.initialising(ctx)) {
            return;
        }
        boolean change = changes
                || programClass(owner.getClass()) && !JdkCallsRt.inheritsExplored(owner.getClass());
        if (change) {
            machine.drain(ctx);
        }
        String what = jdkClass.substring(jdkClass.lastIndexOf('.') + 1) + "." + name;
        Object target = machine.names.name(ctx, owner);
        machine.step(
                ctx,
                (change ? nz.rd.determino.internal.engine.Op.change(what, target) : nz.rd.determino.internal.engine.Op.use(what, target))
                        .at(machine.site(site).where()));
    }

    /** Whether objects of the class are iterators, by name: a run's copies implement its own copies of the interfaces. */
    private static final ClassValue<Boolean> ITERATES = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> c) {
            if (c.getName().equals("java.util.Iterator")
                    || c.getName().equals("java.util.Enumeration")
                    || c.getName().equals("java.util.Spliterator")) {
                return true;
            }
            for (Class<?> i : c.getInterfaces()) {
                if (get(i)) {
                    return true;
                }
            }
            return c.getSuperclass() != null && get(c.getSuperclass());
        }
    };

    /**
     * The methods of a {@code WeakHashMap} and its views that read by name, and take the entries out whose keys have been
     * collected: two threads that only ask it for what it holds change its table both.
     */
    private static final Set<String> EXPUNGES = Set.of(
            "contains",
            "containsAll",
            "containsKey",
            "containsValue",
            "equals",
            "forEach",
            "get",
            "getOrDefault",
            "hashCode",
            "isEmpty",
            "iterator",
            "size",
            "spliterator",
            "stream",
            "toArray",
            "toString");

    /** Whether a class is the run's {@code WeakHashMap}, or extends it. */
    private static final ClassValue<Boolean> WEAK = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> c) {
            for (Class<?> k = c; k != null; k = k.getSuperclass()) {
                if (Program.isCopy(k) && k.getName().equals("java.util.WeakHashMap")) {
                    return true;
                }
            }
            return false;
        }
    };

    /** Whether {@code map} is a LinkedHashMap in access order, whose {@code get} is "a structural modification", as its contract says. */
    private static boolean movesWhatItGets(Object map) {
        Field f = ACCESS_ORDER.get(map.getClass());
        try {
            return f != null && f.getBoolean(map);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** {@code LinkedHashMap.accessOrder}, of a run's copy or a class of the program's that extends it; null for any other class. */
    private static final ClassValue<Field> ACCESS_ORDER = new ClassValue<>() {
        @Override
        protected Field computeValue(Class<?> c) {
            for (Class<?> k = c; k != null && !JdkClasses.isJdk(k); k = k.getSuperclass()) {
                if (Program.isCopy(k) && k.getName().equals("java.util.LinkedHashMap")) {
                    try {
                        Field f = k.getDeclaredField("accessOrder");
                        f.setAccessible(true);
                        return f;
                    } catch (NoSuchFieldException e) {
                        return null; // Another JDK's: get is a read then, by its name.
                    }
                }
            }
            return null;
        }
    };

    /** Whether {@code earlier}, another thread's, doesn't happen before what thread {@code t} does now. */
    private static boolean concurrent(Use earlier, ThreadClock t) {
        return earlier.thread != t.index && t.clock.get(earlier.thread) < earlier.at;
    }

    private void report(Ctx ctx, Object used, Object owner, Use earlier, Use now) {
        String claim = programClass(owner.getClass()) && !JdkCallsRt.inheritsChecked(owner.getClass())
                ? ", which the scenario treats as " + Program.view(owner.getClass()) + " (a claim this use breaks,"
                        + " not a proven bug)"
                : ", which isn't thread-safe";
        machine.engine()
                .fail(
                        Outcome.Kind.CONCURRENT_USE,
                        machine.names.name(ctx, used) + ", a " + JdkCallsRt.jdkClass(used.getClass()) + claim
                                + ": " + describe(earlier) + ", and " + describe(now)
                                + ", with no happens-before between them. If the program means it, concurrentUse("
                                + JdkCallsRt.jdkClass(owner.getClass()) + ")=EXPLORED turns this check off for the class");
    }

    /**
     * Whether nothing can change an object of the program's class {@code c}: its fields are all final, and of values that
     * nothing changes either. An enum constant with an id and a name, a record of numbers: every use of one only reads it.
     */
    private static final ClassValue<Boolean> CHANGELESS = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> c) {
            if (!programClass(c)) {
                return false; // The JDK's go by their methods' names (CHANGES).
            }
            for (Class<?> k = c; k != Object.class && k != Enum.class && k != Record.class; k = k.getSuperclass()) {
                if (JdkClasses.isJdk(k) || Program.isCopy(k)) {
                    return false;
                }
                for (Field f : k.getDeclaredFields()) {
                    int m = f.getModifiers();
                    if (!Modifier.isStatic(m) && !(Modifier.isFinal(m) && plainValue(f.getType()))) {
                        return false;
                    }
                }
            }
            return true;
        }
    };

    /** An enum constant is one: a use of what it holds is a call on that constant. */
    private static boolean plainValue(Class<?> t) {
        return t.isPrimitive()
                || t == String.class
                || t == Class.class
                || t.isEnum()
                || t == Boolean.class
                || t == Character.class
                || t == Byte.class
                || t == Short.class
                || t == Integer.class
                || t == Long.class
                || t == Float.class
                || t == Double.class;
    }

    /** Whether objects of {@code c} are the program's own class's, not a copy's of the JDK's. */
    private static boolean programClass(Class<?> c) {
        return Program.view(c) != null && !Program.isCopy(c);
    }

    private String describe(Use use) {
        String at = use.call + " on thread \"" + use.threadName + "\" at " + machine.site(use.site).where();
        if (use.from == null) {
            return at;
        }
        String in = use.from.getClassName();
        return at + ", called from " + in.substring(in.lastIndexOf('.') + 1) + "." + Lambdas.written(use.from.getMethodName()) + ":"
                + use.from.getLineNumber();
    }

    /** The object a use of {@code o} is a use of: following an iterator's or a view's owner up to the collection. */
    static Object owner(Object o) {
        Field f = OWNER.get(o.getClass());
        Object up;
        try {
            up = f == null ? null : f.get(o);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        return up == null ? o : owner(up);
    }

    /** {@code Collections.enumeration(c)}'s class, whichever number it has: it holds the collection's iterator. */
    private static final java.util.regex.Pattern COLLECTIONS_ENUMERATION =
            java.util.regex.Pattern.compile("java\\.util\\.Collections\\$[0-9]+");

    /**
     * A copy's field that holds its owner: its outer instance ({@code this$0}), or {@link #OWNER_FIELDS}'s, the
     * nearest up its superclasses.
     */
    private static final ClassValue<Field> OWNER = new ClassValue<>() {
        @Override
        protected Field computeValue(Class<?> c) {
            for (Class<?> k = c; !JdkClasses.isJdk(k); k = k.getSuperclass()) {
                if (!Program.isCopy(k)) {
                    continue; // The program's own subclass: its owner is the copy's.
                }
                String name = Program.definedName(k).substring(Program.SURROGATE_BINARY.length());
                String own = COLLECTIONS_ENUMERATION.matcher(name).matches() ? "i" : OWNER_FIELDS.get(name);
                for (Field f : k.getDeclaredFields()) {
                    if (f.isSynthetic() && f.getName().startsWith("this$")
                            || f.getName().equals(own)) {
                        f.setAccessible(true);
                        return f;
                    }
                }
            }
            return null;
        }
    };

    /**
     * The object a view or a wrapper of the JDK's shows, whatever object it is, up to one that is neither: {@link #owner},
     * and the same for the host's own ({@code Collections.newSetFromMap}, with java.util outside). {@code o} if none.
     */
    static Object shown(Object o) {
        Object at = o;
        while (true) {
            Object up = owner(at);
            long offset = up == at ? HOST_OWNER.get(at.getClass()) : 0;
            if (offset > 0) {
                up = HostUnsafe.getReference(at, offset);
            }
            if (up == null || up == at) {
                return at;
            }
            at = up;
        }
    }

    /** Whether an object of {@code c} may show another ({@link #shown}). */
    static boolean mayShow(Class<?> c) {
        return OWNER.get(c) != null || HOST_OWNER.get(c) > 0;
    }

    /** Where an object of the host's holds its owner, by {@link #OWNER_FIELDS}; 0 if it isn't a view. */
    private static final ClassValue<Long> HOST_OWNER = new ClassValue<>() {
        @Override
        protected Long computeValue(Class<?> c) {
            if (!JdkClasses.isJdk(c) || !HostUnsafe.available()) {
                return 0L;
            }
            for (Class<?> k = c; k != null; k = k.getSuperclass()) {
                String own = OWNER_FIELDS.get(k.getName());
                for (Field f : own == null ? new Field[0] : k.getDeclaredFields()) {
                    if (f.getName().equals(own)) {
                        return HostUnsafe.objectFieldOffset(f);
                    }
                }
            }
            return 0L;
        }
    };
}

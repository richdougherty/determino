package nz.rd.determino.internal.sandbox;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import nz.rd.determino.Sandbox;

/**
 * The run's own tracing collector ({@link Sandbox#preciseGc}): it finds what is reachable itself instead of asking
 * the host's collector which referents died, so a collection clears the same references on every host, whatever the
 * host's compiler did with a dead local, and replays exactly.
 *
 * <p>Roots: the statics of the run's classes, what each live thread's frames hold, the objects of held monitors,
 * the threads themselves, and what the memory model could still return. A frame holds its reference locals (a
 * hook at every store), and, until its operand stack is next empty, every reference a call returned into it and
 * every object it made (a hook after each: a value on the stack is as live as one in a local). Edges: what an
 * object's fields and elements hold now, read from memory, whoever wrote them.
 *
 * <p>The order is the specification's ({@code java.lang.ref}): soft references keep their referents unless memory
 * is short; then weak references to what is not strongly reachable are cleared; then phantom ones. A reference that
 * is itself unreachable is never cleared or enqueued.
 */
final class Collector {
    private static final int SOFT = 0;
    private static final int WEAK = 1;
    private static final int PHANTOM = 2;

    /** One frame: its reference locals by slot, and what it holds only on its operand stack for now. */
    private static final class Frame {
        Object[] slots;
        Object[] temps = new Object[4];
        int tempsN;

        Frame(Object[] slots) {
            this.slots = slots;
        }
    }

    private final Machine machine;
    /** Each thread's frames, by the thread's id. */
    private final Map<String, ArrayList<Frame>> stacks = new HashMap<>();

    Collector(Machine machine) {
        this.machine = machine;
    }

    private ArrayList<Frame> stack(String thread) {
        return stacks.computeIfAbsent(thread, k -> new ArrayList<>());
    }

    private Frame top(String thread) {
        ArrayList<Frame> stack = stacks.get(thread);
        return stack == null || stack.isEmpty() ? null : stack.get(stack.size() - 1);
    }

    void enter(String thread, Object[] slots) {
        stack(thread).add(new Frame(slots));
    }

    void exit(String thread) {
        ArrayList<Frame> stack = stacks.get(thread);
        if (stack != null && !stack.isEmpty()) {
            stack.remove(stack.size() - 1);
        }
    }

    /** A local was stored: it holds this now (null: nothing). */
    void local(String thread, int slot, Object v) {
        Frame f = top(thread);
        if (f == null) {
            return;
        }
        if (f.slots == null) {
            f.slots = new Object[Math.max(slot + 1, 4)];
        } else if (slot >= f.slots.length) {
            f.slots = java.util.Arrays.copyOf(f.slots, slot + 4);
        }
        f.slots[slot] = v;
    }

    // ---- the heap: what exists is charged to it, by a model of one JVM's object sizes ----

    /** What the run has made or been shown, and what each takes. Strongly: until a collection finds it dead, it is the heap. */
    private final Map<Object, Long> sizes = new IdentityHashMap<>();

    private long used;

    long used() {
        return used;
    }

    /**
     * Objects a collection freed, and whether freeing it showed (a reference to it was cleared, it was finalized). An
     * object can come back: one the host holds where the collector can't see (a JDK singleton such as {@code Runtime},
     * a lambda cached by its call site). If nothing showed, it is simply kept from then on. If something did, the
     * collection was wrong and every result after it would be fiction: the run ends, saying so.
     */
    private final nz.rd.determino.internal.sandbox.WeakIdentityMap<Boolean> freed =
            new nz.rd.determino.internal.sandbox.WeakIdentityMap<>();
    /** Objects shown to the program again after being freed unseen: the host holds them, so they are roots. */
    private final List<Object> hostHeld = new ArrayList<>();

    private void charge(Object o) {
        if (!sizes.containsKey(o)) {
            Boolean showed = freed.remove(o);
            if (showed != null) {
                if (showed) {
                    machine.heap.collectorWasWrong(
                            "the run's collector freed a " + o.getClass().getName()
                                    + " that the program still reaches, through an edge it cannot see (something outside the run holds it)");
                }
                hostHeld.add(o);
            }
            long bytes = sizeOf(o);
            sizes.put(o, bytes);
            used += bytes;
            if (FINALIZER.get(o.getClass()) != null && finalized.get(o) == null) {
                finalizable.add(o);
            }
        }
    }

    // ---- finalization (JLS 12.6): once, on the run's own Finalizer thread ----

    /** Objects with a finalizer that hasn't been handed over, in the order they were made. */
    private final List<Object> finalizable = new ArrayList<>();
    /** Objects whose finalizer is out with the Finalizer thread: reachable until it returns, and what they reach. */
    private final List<Object> finalizing = new ArrayList<>();
    /** For an object with a finalizer, what the end of its constructor is published through to it (JLS 12.6). */
    private final nz.rd.determino.internal.sandbox.WeakIdentityMap<Object> constructed =
            new nz.rd.determino.internal.sandbox.WeakIdentityMap<>();

    /** The end of a constructor of {@code o}'s, which has a finalizer: it happens before the finalizer starts. */
    void constructed(nz.rd.determino.internal.engine.Ctx ctx, Object o) {
        machine.release(ctx, constructed.computeIfAbsent(o, Object::new));
    }

    /** The finalizer of {@code o} is about to run. */
    void finalizes(nz.rd.determino.internal.engine.Ctx ctx, Object o) {
        Object order = constructed.get(o);
        if (order != null) { // Else its constructor threw.
            machine.acquire(ctx, order);
        }
    }

    /** What the last collection found to finalize, for the caller to hand over. */
    private final List<Object> pending = new ArrayList<>();
    /** Objects whose finalizer has been handed over: never again, even if one is resurrected and dies a second time. */
    private final nz.rd.determino.internal.sandbox.WeakIdentityMap<Boolean> finalized =
            new nz.rd.determino.internal.sandbox.WeakIdentityMap<>();

    /** A class of the run's that overrides {@code finalize()} (renamed by the rewriter), up its own classes. */
    static final ClassValue<java.lang.reflect.Method> FINALIZER = new ClassValue<>() {
        @Override
        protected java.lang.reflect.Method computeValue(Class<?> c) {
            for (Class<?> k = c; k != null && Program.loaderOf(k) instanceof Program.Loader; k = k.getSuperclass()) {
                try {
                    java.lang.reflect.Method m = k.getDeclaredMethod(SiteRewriter.FINALIZE);
                    m.setAccessible(true);
                    return m;
                } catch (NoSuchMethodException | RuntimeException e) {
                    // Up the hierarchy, or none.
                }
            }
            return null;
        }
    };

    /** The Finalizer thread returned from an object's finalizer: it lives or dies by the program now. */
    void finalizerDone(Object o) {
        finalizing.removeIf(x -> x == o);
    }

    /** What the last collection scheduled for finalization; taken once. */
    Object[] takeFinalizers() {
        Object[] out = pending.toArray();
        pending.clear();
        return out;
    }

    /**
     * Before a {@code new}'s constructor runs: if the object doesn't fit, a collection (soft references too), and if
     * it still doesn't, the allocation fails, before any constructor could have published {@code this}.
     */
    void allocate(nz.rd.determino.internal.engine.Ctx ctx, Class<?> c) {
        long heap = machine.heap.size();
        if (heap <= 0 || used + SHALLOW.get(c) <= heap || machine.heap.collecting()) {
            return;
        }
        machine.heap.pressure(ctx);
        if (used + SHALLOW.get(c) > heap) {
            throw heapFull();
        }
    }

    /** The run's own OutOfMemoryError: made in the run, so the program's to handle (Faults.handled). */
    private static OutOfMemoryError heapFull() {
        OutOfMemoryError e = new OutOfMemoryError("Java heap space");
        FaultsRt.made(e);
        return e;
    }

    /** A new array: charged exactly, and if that is more than the heap holds after a collection, it was never made. */
    void array(nz.rd.determino.internal.engine.Ctx ctx, Object a) {
        saw(ctx.id(), a);
        inner(a, this::charge);
        long heap = machine.heap.size();
        if (heap <= 0 || used <= heap || machine.heap.collecting()) {
            return;
        }
        machine.heap.pressure(ctx);
        if (used > heap) {
            uncharge(a);
            inner(a, this::uncharge);
            throw heapFull();
        }
    }

    private void uncharge(Object o) {
        Long bytes = sizes.remove(o);
        if (bytes != null) {
            used -= bytes;
        }
    }

    /** The arrays a new array of more dimensions was made with, which one instruction makes with it. */
    private static void inner(Object array, Consumer<Object> each) {
        if (array instanceof Object[] outer
                && outer.getClass().getComponentType().isArray()) {
            for (Object o : outer) {
                if (o != null) {
                    each.accept(o);
                    inner(o, each);
                }
            }
        }
    }

    private static final long HEADER = 16;

    private static long align(long n) {
        return (n + 7) & ~7L;
    }

    /** 16-byte headers, 4-byte references, 8-byte alignment. */
    private static long sizeOf(Object o) {
        if (o instanceof String s) {
            return align(24 + 2L * s.length());
        }
        Class<?> c = o.getClass();
        if (c.isArray()) {
            return align(HEADER + (long) java.lang.reflect.Array.getLength(o) * width(c.getComponentType()));
        }
        return SHALLOW.get(c);
    }

    private static long width(Class<?> c) {
        return !c.isPrimitive() || c == int.class || c == float.class
                ? 4
                : c == long.class || c == double.class ? 8 : c == short.class || c == char.class ? 2 : 1;
    }

    private static final ClassValue<Long> SHALLOW = new ClassValue<>() {
        @Override
        protected Long computeValue(Class<?> c) {
            if (c == Class.class) {
                return 0L; // Classes live and die with their loaders.
            }
            long size = HEADER;
            for (Class<?> k = c; k != null && k.getClassLoader() == c.getClassLoader(); k = k.getSuperclass()) {
                for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        size += width(f.getType());
                    }
                }
            }
            return align(size);
        }
    };

    /** A reference the frame has on its operand stack: held until the stack is next empty. It exists, so it is charged. */
    void saw(String thread, Object v) {
        if (v != null) {
            charge(v);
        }
        Frame f = top(thread);
        if (f != null && v != null) {
            if (f.tempsN == f.temps.length) {
                f.temps = java.util.Arrays.copyOf(f.temps, f.tempsN * 2);
            }
            f.temps[f.tempsN++] = v;
        }
    }

    /** The frame's operand stack is empty: what it held only there is in a local, in the heap, or gone. */
    void statement(String thread) {
        Frame f = top(thread);
        if (f != null && f.tempsN > 0) {
            java.util.Arrays.fill(f.temps, 0, f.tempsN, null);
            f.tempsN = 0;
        }
    }

    void ended(String thread) {
        stacks.remove(thread);
    }

    /**
     * A collection in {@code process} (its class loader): the references it cleared, for its Reference Handler. What
     * other processes only reach weakly, or have still to finalize, stays: their own collections decide it.
     */
    Object[] collect(boolean clearSoft, Gc refs, Object process) {
        Set<Object> live = Collections.newSetFromMap(new IdentityHashMap<>());
        ArrayDeque<Object> work = new ArrayDeque<>();
        Consumer<Object> push = v -> {
            if (v != null && live.add(v)) {
                work.add(v);
            }
        };
        machine.heap.roots(push);
        // The JDK's classes and determino's are never unloaded: a weak reference to one is never cleared.
        for (Gc.Entry e : refs.all) {
            if (e.referent instanceof Class<?> c && !(Program.loaderOf(c) instanceof Program.Loader)) {
                push.accept(c);
            }
        }
        for (Object o : sizes.keySet()) {
            if (o instanceof Class<?> c && !(Program.loaderOf(c) instanceof Program.Loader)) {
                push.accept(c);
            }
        }
        for (Object o : hostHeld) {
            push.accept(o);
        }
        for (ArrayList<Frame> stack :
                stacks.values()) { // Of the threads still running: one that ends takes its frames with it.
            for (Frame f : stack) {
                if (f.slots != null) {
                    for (Object v : f.slots) {
                        push.accept(v);
                    }
                }
                for (int i = 0; i < f.tempsN; i++) {
                    push.accept(f.temps[i]);
                }
            }
        }
        close(work, live, push);

        List<Object> cleared = new ArrayList<>();
        Set<Object> clearedReferents = Collections.newSetFromMap(new IdentityHashMap<>());
        // Soft references: under pressure they all go; otherwise each keeps its referent, and what that reaches,
        // alive like a strong edge. To a fixed point: a soft reference kept alive by another's referent counts too.
        Set<Gc.Entry> softDone = Collections.newSetFromMap(new IdentityHashMap<>());
        for (boolean grew = true; grew; ) {
            grew = false;
            for (Gc.Entry e : refs.all) {
                boolean mine = e.process == process;
                if (mine && e.kind != SOFT || e.referent == null || !reachable(e, live) || !softDone.add(e)) {
                    continue;
                }
                grew = true;
                if (mine && clearSoft) {
                    if (!live.contains(e.referent)) {
                        clearedReferents.add(e.referent);
                        e.referent = null;
                        cleared.add(e.reference.get());
                    }
                } else {
                    push.accept(e.referent);
                }
            }
            close(work, live, push);
        }
        clear(
                WEAK,
                refs,
                live,
                cleared,
                clearedReferents); // Weakly reachable is not finalizer-reachable: these go first.
        // A dead object with a finalizer not yet run comes back for it, and what it reaches with it, until the
        // finalizer returns. Its phantom references wait for the real death.
        for (var it = finalizable.iterator(); it.hasNext(); ) {
            Object o = it.next();
            if (live.contains(o)) {
                continue;
            }
            Object of = o.getClass().getClassLoader();
            if (of != process) {
                if (machine.world.nodes.byName.values().stream().anyMatch(n -> n.alive && n.loader == of)) {
                    push.accept(o); // Another process's, whose own collection will find it.
                } else {
                    it.remove(); // Of a process that has ended: a JVM's end runs no finalizers.
                }
            } else {
                it.remove();
                finalized.computeIfAbsent(o, () -> Boolean.TRUE);
                finalizing.add(o);
                pending.add(o);
            }
        }
        for (Object o : finalizing) {
            push.accept(o);
        }
        close(work, live, push);
        clear(PHANTOM, refs, live, cleared, clearedReferents);
        refs.all.removeIf(e -> !reachable(e, live)); // Garbage references: nothing will ask them again.
        // The dead give their memory back. The host reclaims the objects when it likes; nothing here depends on it.
        for (var it = sizes.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Object, Long> e = it.next();
            Object dead = e.getKey();
            if (!live.contains(dead)) {
                used -= e.getValue();
                it.remove();
                freed.put(dead, clearedReferents.contains(dead) || finalized.get(dead) != null);
            }
        }
        return cleared.toArray();
    }

    private static void clear(int kind, Gc refs, Set<Object> live, List<Object> cleared, Set<Object> clearedReferents) {
        for (Gc.Entry e : refs.all) {
            if (e.kind == kind && e.referent != null && reachable(e, live) && !live.contains(e.referent)) {
                clearedReferents.add(e.referent);
                e.referent = null;
                cleared.add(e.reference.get());
            }
        }
    }

    private static boolean reachable(Gc.Entry e, Set<Object> live) {
        Object r = e.reference.get();
        return r != null && live.contains(r);
    }

    private void close(ArrayDeque<Object> work, Set<Object> live, Consumer<Object> push) {
        while (!work.isEmpty()) {
            Object o = work.poll();
            Edges.forEach(o, push);
            machine.heap.edges(o, push);
        }
    }
}

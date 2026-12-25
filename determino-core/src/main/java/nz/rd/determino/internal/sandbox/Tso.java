package nz.rd.determino.internal.sandbox;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.internal.sandbox.Nodes.Node;
import nz.rd.determino.internal.sandbox.Sites.Site;

/**
 * X86_64's total store order: each thread's plain stores wait in its own store buffer, an agent of the engine whose
 * step lets the oldest reach memory, and the thread reads its own buffered stores first (store forwarding). A
 * locked instruction, a volatile store, a monitor or the thread's end drains the buffer. Under the other models
 * there are no buffers and every method here leaves memory alone.
 */
final class Tso {
    private final Machine machine;
    /** Whether the run's model is X86_64: only then are stores buffered. */
    final boolean on;
    /** What the JVM emits around each access, as far as a store buffer cares: where it waits for the buffer. */
    final Mapping mapping = Mapping.hotSpot(nz.rd.determino.MemoryModel.X86_64);

    Tso(Machine machine, boolean on) {
        this.machine = machine;
        this.on = on;
    }

    /** Each thread's buffer, by the thread's id, made at its first store. */
    final Map<String, Buffer> buffers = new HashMap<>();

    /**
     * A store waiting in a buffer: to a field ({@code index} -1), to an array's element, to the elements an access
     * wider or narrower than one covers ({@code span}, {@code index} its first), or to one of the JDK's atomics left
     * outside ({@code key} its value's name, {@code apply} the store itself).
     */
    record Store(
            Site site,
            Node node,
            Object object,
            int index,
            Object value,
            String location,
            Span span,
            String key,
            Consumer<Object> apply) {
        Store(Site site, Node node, Object object, int index, Object value, String location) {
            this(site, node, object, index, value, location, null, null, null);
        }

        /** Whether it is a store to field {@code f} of {@code o}. */
        boolean isField(Object o, Site f) {
            return apply == null
                    && span == null
                    && index < 0
                    && object == o
                    && site.name().equals(f.name())
                    && site.owner().equals(f.owner());
        }

        /** Whether it is a store to array elements. */
        boolean isElements() {
            return apply == null && index >= 0;
        }

        /** Whether it writes element {@code i} of {@code array}, or some of its bytes. */
        boolean covers(Object array, int i) {
            return isElements() && object == array && index <= i && i <= last();
        }

        int last() {
            return span == null ? index : span.last();
        }

        /** Whether the two write one location, or bytes of one: they stay in order. */
        boolean overlaps(Store o) {
            if (object != o.object || (apply == null) != (o.apply == null) || isElements() != o.isElements()) {
                return false;
            }
            return apply != null
                    ? key.equals(o.key)
                    : isElements()
                            ? index <= o.last() && o.index <= last()
                            : site.name().equals(o.site.name()) && site.owner().equals(o.site.owner());
        }
    }

    /** The bytes an access to a primitive array writes: {@code width} bytes at {@code at} from its base, elements {@code first..last}. */
    record Span(int last, long at, int width, int scale, long bits) {}

    /**
     * A thread's store buffer under X86_64: an agent whose step lets its oldest store reach memory. Eager, so the
     * usual run has no store waiting and is sequentially consistent.
     */
    final class Buffer extends Engine.Internal {
        /** Oldest first. A list, as the compiler may put a plain store ahead of others ({@link #buffered}). */
        final LinkedList<Store> stores = new LinkedList<>();
        /**
         * How many of {@link #stores} are to each field, by object (identity) and field: a read of a field the thread
         * has no store to in its buffer skips the scan, which a spinning thread with a long buffer would make each turn.
         */
        private final IdentityHashMap<Object, Map<String, Integer>> fields = new IdentityHashMap<>();
        /** How many of the oldest stores a new one may not go ahead of: those before the last compiler barrier. */
        int fenced;

        /** How many of {@link #stores} are to array elements: asked at the end of every method, too often to look through all. */
        private int elements;

        /** Whether a store to an array element is in the buffer. */
        boolean holdsElements() {
            return elements > 0;
        }

        void added(Store s) {
            elements += s.isElements() ? 1 : 0;
            if (s.apply() == null && s.span() == null && s.index() < 0) {
                fields.computeIfAbsent(s.object(), k -> new HashMap<>())
                        .merge(machine.program.sites.key(s.site()), 1, Integer::sum);
            }
        }

        void removed(Store s) {
            elements -= s.isElements() ? 1 : 0;
            if (s.apply() == null && s.span() == null && s.index() < 0) {
                Map<String, Integer> m = fields.get(s.object());
                String key = machine.program.sites.key(s.site());
                if (m != null && m.merge(key, -1, Integer::sum) <= 0) {
                    m.remove(key);
                    if (m.isEmpty()) {
                        fields.remove(s.object());
                    }
                }
            }
        }

        void cleared() {
            stores.clear();
            fields.clear();
            elements = 0;
        }

        /** Whether a store to field {@code f} of {@code o} is in the buffer. */
        boolean holds(Object o, Site f) {
            Map<String, Integer> m = fields.get(o);
            return m != null && m.containsKey(machine.program.sites.key(f));
        }

        /** What a store and a store reaching memory both change: a store that joins a buffer already left behind is left behind with it. */
        final Op.Unsaid queue;

        final String thread;
        final Ctx owner;

        Buffer(Ctx thread) {
            super("buffer of " + thread.id(), Engine.Rank.EAGER);
            queue = new Op.Unsaid("buffer of " + thread.id());
            this.thread = thread.id();
            this.owner = thread;
        }

        @Override
        protected Ctx processorOf() {
            return owner;
        }

        /** The head store {@link #pending} was last made for, and that op: asked several times a step, made once. */
        private Store head;

        private Op pending;

        @Override
        protected Op pending() {
            Store first = stores.peek();
            if (first != head) {
                head = first;
                Op op = Op.change("store reaches memory:", first.location());
                if (first.span() != null) {
                    op = ByteSpans.covering(
                            op,
                            machine.names.name(owner, first.object()),
                            first.index(),
                            first.span().last(),
                            true);
                }
                pending = machine.compiler.reachingMemory(op.changing(queue));
            }
            return pending;
        }

        @Override
        protected boolean enabled() {
            return !stores.isEmpty();
        }

        @Override
        protected boolean over() {
            return stores.isEmpty() && owner.ended(owner); // Only its thread fills it.
        }

        @Override
        protected void step(Engine.Spi e) {
            Store s = stores.poll();
            removed(s);
            fenced = Math.max(0, fenced - 1);
            if (s.apply() != null) {
                s.apply().accept(s.value());
            } else if (s.span() != null) {
                Object array = s.object();
                Class<?> type = array.getClass().getComponentType();
                Span span = s.span();
                for (int i = s.index(); i <= span.last(); i++) {
                    Object old = machine.memory.element(array).get(array, i);
                    machine.memory
                            .element(array)
                            .setVolatile(
                                    array,
                                    i,
                                    Bytes.withBytes(type, old, i, span.scale(), span.at(), span.width(), span.bits()));
                    if (machine.compiler.loadScheduling()) {
                        machine.compiler.written(
                                thread,
                                array,
                                "[" + i + "]",
                                old,
                                machine.memory.element(array).get(array, i));
                    }
                }
            } else if (s.index() >= 0) {
                Object old = machine.memory.element(s.object()).get(s.object(), s.index());
                machine.memory.element(s.object()).setVolatile(s.object(), s.index(), s.value());
                if (machine.compiler.loadScheduling()) {
                    machine.compiler.written(
                            thread,
                            s.object(),
                            "[" + s.index() + "]",
                            old,
                            machine.memory.element(s.object()).get(s.object(), s.index()));
                }
            } else {
                Object old =
                        machine.compiler.loadScheduling() ? machine.memory.get(s.site(), s.node(), s.object()) : null;
                machine.memory.set(s.site(), s.node(), s.object(), s.value());
                if (machine.compiler.loadScheduling()) {
                    machine.compiler.written(
                            thread,
                            s.object(),
                            machine.program.sites.key(s.site()),
                            old,
                            machine.memory.get(s.site(), s.node(), s.object()));
                }
                if (machine.compiler.promisesOpen()) {
                    machine.compiler.keep(
                            thread,
                            s.object(),
                            machine.program.sites.key(s.site()),
                            machine.memory.get(s.site(), s.node(), s.object()));
                }
            }
        }
    }

    Buffer buffer(Ctx ctx) {
        return buffers.computeIfAbsent(ctx.id(), id -> {
            Buffer made = new Buffer(ctx);
            machine.engine().add(made);
            return made;
        });
    }

    /** Under X86_64 a store changes its thread's buffer as well as (in time) its location. */
    Op stored(Ctx ctx, Op op) {
        return on && !machine.initialising(ctx) ? op.changing(buffer(ctx).queue) : op;
    }

    /**
     * Puts a store in its thread's buffer: last, or with {@link ScopedAnomaly#STORE_SCHEDULING} and if {@code plain}, where the
     * compiler may have scheduled it: ahead of earlier stores to other locations made since the last compiler
     * barrier (a choice). A store that isn't plain is itself a barrier: nothing goes ahead of it.
     */
    void buffered(Ctx ctx, Store store, boolean plain) {
        Buffer b = buffer(ctx);
        // From the newest store back (the list is linked: by index, each step would walk it), to the barrier or the
        // newest store to the same location, which this one may not go ahead of.
        int earliest = b.fenced;
        int at = b.stores.size();
        boolean scheduled = plain && machine.compiler.storeScheduling(store.site()) && !machine.initialising(ctx);
        List<String> ahead = new ArrayList<>();
        var it = b.stores.listIterator(at);
        for (int i = at - 1; scheduled && i >= earliest; i--) {
            Store s = it.previous();
            if (s.overlaps(store)) {
                earliest = i + 1; // One location's stores stay in order.
                break;
            }
            if (scheduled) {
                ahead.add("ahead of the store to " + s.location());
            }
        }
        if (scheduled && earliest < at) {
            List<String> options = new ArrayList<>();
            options.add("in program order");
            options.addAll(ahead);
            at -= ctx.choose("the compiler's place for the store to " + store.location(), options, 0.3);
        }
        b.stores.add(at, store);
        b.added(store);
        if (!plain) {
            b.fenced = b.stores.size();
            machine.compiler.loadBarrier(
                    ctx); // C2's barriers around a volatile or release store order the loads after it too.
        }
    }

    /**
     * The thread leaves the monitor on {@code o}, which HotSpot has inflated: C2's code for that ({@code fast_unlock} in
     * {@code c2_MacroAssembler_x86.cpp}) is a plain store of no owner, with no fence unless others are queued, unlike the
     * {@code lock cmpxchg} that leaves a stack lock. So it waits in the buffer behind the block's stores, and what the
     * thread reads next may come before all of them. (Interpreted code and C1's always fence: with the buffer let go at
     * once, that is a run too.)
     */
    void unlocked(Ctx ctx, Object o, String name, Runnable free) {
        machine.compiler.settlePromises(ctx);
        buffered(ctx, new Store(null, null, o, -1, null, name, null, "monitor", v -> free.run()), false);
    }

    /**
     * Which fields of which objects are final and written, by the JVM itself, but for the other threads wait in the
     * constructing thread's buffer: by object (identity) and field, that thread.
     */
    private final IdentityHashMap<Object, Map<String, String>> waiting = new IdentityHashMap<>();

    /**
     * A constructor that may have let its object out has written its final field {@code f}, in its place among the thread's
     * stores: only the JVM may make that write, so it is in memory at once, and until the thread's buffer comes to it the
     * other threads are given {@code zero} ({@link #isWaiting}).
     */
    void finalWritten(Ctx ctx, Object o, Site f, String location, Object zero, Object value) {
        String key = machine.program.sites.key(f);
        String thread = ctx.id();
        waiting.computeIfAbsent(o, k -> new HashMap<>()).put(key, thread);
        Consumer<Object> reached = v -> {
            Map<String, String> fields = waiting.get(o);
            fields.remove(key);
            if (fields.isEmpty()) {
                waiting.remove(o);
            }
            if (machine.compiler.loadScheduling()) {
                machine.compiler.written(thread, o, key, zero, value);
            }
        };
        buffered(ctx, new Store(f, machine.world.nodes.node(ctx), o, -1, value, location, null, key, reached), true);
    }

    /** Whether field {@code f} of {@code o}, a final one, is still unwritten to {@code ctx}'s thread. */
    boolean isWaiting(Ctx ctx, Object o, Site f) {
        if (waiting.isEmpty()) {
            return false;
        }
        Map<String, String> fields = waiting.get(o);
        String thread = fields == null ? null : fields.get(machine.program.sites.key(f));
        return thread != null && !thread.equals(ctx.id());
    }

    /** Where the compiler keeps the order of stores: no later store goes ahead of the thread's buffered ones. */
    void storeBarrier(Ctx ctx) {
        Buffer b = buffers.get(ctx.id());
        if (b != null) {
            b.fenced = b.stores.size();
        }
    }

    /** What {@link #forwarded} returns when the thread's buffer holds no store to the location. */
    static final Object NOT_BUFFERED = new Object();

    /**
     * Element {@code index} of {@code array} as the thread reads it under X86_64: from its own buffered stores to it
     * (store forwarding), memory's value ({@code memory}) with each of them over it, oldest first, so a store of
     * some of its bytes has the rest from memory; or {@link #NOT_BUFFERED} if there are none.
     */
    Object forwarded(Ctx ctx, Object array, int index, Object memory) {
        Buffer b = buffers.get(ctx.id());
        if (b == null || !b.holdsElements()) {
            return NOT_BUFFERED;
        }
        Object value = NOT_BUFFERED;
        for (Store s : b.stores) {
            if (s.covers(array, index)) {
                Object over = value == NOT_BUFFERED ? memory : value;
                Span span = s.span();
                value = span == null
                        ? s.value()
                        : Bytes.withBytes(
                                array.getClass().getComponentType(),
                                over,
                                index,
                                span.scale(),
                                span.at(),
                                span.width(),
                                span.bits());
            }
        }
        return value;
    }

    /** Field {@code f} of {@code o} as the thread reads it: its own newest buffered store there, or {@link #NOT_BUFFERED}. */
    Object forwarded(Ctx ctx, Object o, Site f) {
        Buffer b = buffers.get(ctx.id());
        if (b != null && b.holds(o, f)) {
            for (var it = b.stores.descendingIterator(); it.hasNext(); ) {
                Store s = it.next();
                if (s.isField(o, f)) {
                    return s.value();
                }
            }
        }
        return NOT_BUFFERED;
    }

    /** Waits for this thread's stores to reach memory: what a locked instruction, a monitor or a thread's end does. */
    void drain(Ctx ctx) {
        machine.compiler.settlePromises(ctx);
        // The thread lets its own stores through, a step each: it is the processor that drains its buffer, so a
        // thread at a locked instruction is not a thread waiting for someone else (and the usual order doesn't
        // take it for one). The buffer may still get there first, by a departure.
        Buffer b = buffers.get(ctx.id());
        while (b != null && !b.stores.isEmpty()) {
            if (machine.initialising(ctx)) {
                b.step(machine.engine());
            } else {
                ctx.stepFor(b);
            }
        }
        machine.compiler.loadBarrier(ctx); // A locked instruction: no load moves above it.
    }

    /** Waits for this thread's stores to arrays to reach memory (and those before them): the JDK may read or write the arrays directly. */
    void drainArrays(Ctx ctx) {
        Buffer b = buffers.get(ctx.id());
        while (b != null && b.holdsElements()) {
            if (machine.initialising(ctx)) {
                b.step(machine.engine());
            } else {
                ctx.stepFor(b);
            }
        }
    }

    /** Waits for all this thread's stores to reach memory, as {@link #drainArrays}: no barrier for its loads. */
    void drainAll(Ctx ctx) {
        Buffer b = buffers.get(ctx.id());
        while (b != null && !b.stores.isEmpty()) {
            if (machine.initialising(ctx)) {
                b.step(machine.engine());
            } else {
                ctx.stepFor(b);
            }
        }
    }

    boolean buffers(Ctx ctx) {
        Buffer b = buffers.get(ctx.id());
        return b != null && !b.stores.isEmpty();
    }

    boolean buffersArrays(Ctx ctx) {
        Buffer b = buffers.get(ctx.id());
        return b != null && b.holdsElements();
    }

    /** The thread was killed with its node: what its buffer held is lost with the process. */
    void discard(Ctx thread) {
        Buffer b = buffers.get(thread.id());
        if (b != null) {
            b.cleared();
        }
    }
}

package nz.rd.determino.internal.sandbox;

import java.lang.reflect.InvocationTargetException;
import java.util.List;
import java.util.function.Consumer;
import nz.rd.determino.Fault;
import nz.rd.determino.Sandbox;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.internal.sandbox.Nodes.Node;
import nz.rd.determino.internal.sandbox.Sites.Site;

/**
 * The run's heap as the program sees it: when a garbage collection happens, which references it clears, and what
 * happens when memory runs short. A collection is a choice of the schedule, made at an allocation or at
 * {@code System.gc()}; the references it clears, and the finalizers it finds, are handed to the run's own Reference
 * Handler and Finalizer threads. With a heap size set, the run's tracing {@link Collector} decides what has died,
 * starting from the roots this class gathers from the machine's parts.
 */
final class Heap {
    private final Machine machine;

    Heap(Machine machine) {
        this.machine = machine;
        this.gc = new Gc(machine.names.byObject::sweep);
        this.collector = machine.program.rewriting.collected() ? new Collector(machine) : null;
    }

    /**
     * The run's references ({@code determino.replace.java.lang.ref}, which the guest's {@code java.lang.ref} becomes)
     * keep their referents here, strongly, so the host's collector never clears one by itself. At a collection each
     * referent is held only through a probe while the host collects, and the references whose probes it cleared are
     * cleared: those whose referents nothing in the run still reaches.
     */
    final Gc gc;

    private boolean collecting;
    /** The run's own tracing collector, if the scenario has one: else the host's decides what has died. */
    final Collector collector;

    /** Where the collector starts from, besides the threads' frames. */
    void roots(Consumer<Object> root) {
        for (Node n : machine.world.nodes.byName.values()) {
            if (n.alive) {
                // The classes the run has used, in the order it did, then the rest of the loader's, which hold
                // nothing of the run (never initialised by it, so their statics are their defaults, or what a JVM
                // initialiser that matters nothing to the run wrote): the same order on a new loader and a reused one.
                java.util.Set<Class<?>> done = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
                for (Class<?> c : n.used) {
                    done.add(c);
                    root.accept(c); // A live loader reaches its classes (a WeakHashMap keyed by one keeps its entry).
                    Edges.statics(c, root);
                }
                for (Class<?> c : n.loader.defined) {
                    if (!done.contains(c)) {
                        root.accept(c);
                        Edges.statics(c, root);
                    }
                }
            }
        }
        machine.monitors.roots(root);
        machine.threads.roots(root);
        if (machine.model != null) {
            machine.model.held(null, root); // The statics' older values, as above.
        }
        for (Tso.Buffer b : machine.tso.buffers.values()) {
            for (Tso.Store s : b.stores) {
                root.accept(s.object()); // A store on its way to memory, and where it is going.
                if (s.value() != null) {
                    root.accept(s.value());
                }
            }
        }
    }

    /** What an object reaches that its own fields don't show: fields kept aside for it. */
    void edges(Object o, Consumer<Object> edge) {
        machine.unsafe.kept(o, edge);
        if (o instanceof Thread t) {
            machine.threads.inherited(t, edge);
        }
        if (machine.model != null) {
            machine.model.held(o, edge); // What a stale read of one of its fields could still return.
        }
    }

    /**
     * Where a collection may happen (an allocation) or must ({@code System.gc()}): the references it cleared, for
     * the run's Reference Handler to enqueue, or null. Whether one happens at an allocation is a choice of the
     * schedule, like any other; without {@link Sandbox#gc} none ever does, and nothing is cleared.
     */
    Object[] gcPoint(Ctx ctx, boolean forced) {
        if (machine.config.options().gc() < 0
                || collecting
                || machine.engine().over()
                || (!forced && (machine.config.options().gc() == 0 || machine.initialising(ctx)))) {
            return null;
        }
        if (!forced
                && ctx.choose(
                                "a garbage collection",
                                List.of("none", "collects"),
                                machine.config.options().gc())
                        == 0) {
            return null;
        }
        if (forced) {
            machine.share(ctx, COLLECTS);
        } else {
            machine.engine().unseen(COLLECTS);
        }
        if (forced && collector == null) {
            // System.gc() is a call: its thread keeps no register copy of a field across it.
            if (machine.model != null) {
                machine.model.compilerBarrier(ctx);
            }
            machine.compiler.barrier(ctx);
        }
        Object[] cleared = collect(ctx, false);
        finalizers(ctx);
        machine.world.nodes.node(ctx).jvm().collections++;
        return cleared;
    }

    /**
     * A reference is made. A collector finds it as every thread left it, at a safepoint: so the Reference Handler, before it
     * enqueues one, has seen what its maker did up to here.
     */
    void created(Ctx ctx, Object reference, Object referent, int kind, boolean queued) {
        gc.created(reference, referent, kind, machine.world.nodes.node(ctx).loader, queued);
        if (queued) {
            machine.release(ctx, gc.order(reference));
        }
    }

    /**
     * What a thread does before {@code Reference.reachabilityFence(object)} happens before a collection clears a reference to
     * it, and that before the reference is enqueued ({@code java.lang.ref}'s memory consistency properties). A reader who
     * finds it cleared by {@code get} is promised nothing.
     */
    void reachabilityFence(Ctx ctx, Object object) {
        for (Gc.Entry e : gc.all) {
            if (e.order != null && e.referent == object) {
                machine.release(ctx, e.order);
            }
        }
    }

    /** What a collection may change: what any reference refers to. */
    private static final Object REFERENTS = new Op.Unsaid("what references refer to");

    /**
     * What it finds dead depends on every step before it: a thread drops an object by returning, or by a local it uses no
     * more, and tells of neither. So a search tries a collection before and after any other thread's step.
     */
    private static final Op COLLECTS = Op.change("System.gc", REFERENTS).changing(Op.ANYTHING);

    /** What {@code reference} refers to is read or cleared: a step on it, and on what a collection may change. */
    void touchesReferent(Ctx ctx, Object reference, String method, boolean clears) {
        String what = "Reference." + method, referent = machine.names.name(ctx, reference) + "'s referent";
        Op op = clears ? Op.change(what, referent) : Op.use(what, referent);
        machine.share(ctx, machine.config.options().gc() < 0 ? op : op.using(REFERENTS));
    }

    /** The bytes the run's tracing collector finds in use ({@code MemoryMXBean}); 0 where the scenario gave it none. */
    long used() {
        return collector == null ? 0 : collector.used();
    }

    /** What the collection found dead with a finalizer not yet run goes to the run's Finalizer thread: guest code, called here. */
    private void finalizers(Ctx ctx) {
        Object[] found = collector == null ? null : collector.takeFinalizers();
        if (found != null && found.length > 0) {
            guestGc(ctx, "finalizeHandOff", found);
        }
    }

    private void guestGc(Ctx ctx, String method, Object[] objects) {
        try {
            Class.forName(
                            Program.SURROGATE.replace('/', '.') + "java.lang.ref.DeterminoGc",
                            true,
                            machine.world.nodes.node(ctx).loader)
                    .getMethod(method, Object[].class)
                    .invoke(null, (Object) objects);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof Error error) {
                throw error; // The run ending, among others.
            }
            throw new IllegalStateException(e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Of the caller's process, as each JVM's collector is its own: no other's references are cleared, nor finalizers run. */
    private Object[] collect(Ctx ctx, boolean soft) {
        Object process = machine.world.nodes.node(ctx).loader;
        collecting = true;
        try {
            if (collector != null) {
                return collector.collect(soft, gc, process);
            }
            machine.compiler.collected();
            if (machine.model != null) {
                machine.model.collected();
            }
            return gc.collect(soft, process);
        } finally {
            collecting = false;
        }
    }

    boolean collecting() {
        return collecting;
    }

    /** The run can't go on: what the collector did would make everything after it fiction. Never returns. */
    void collectorWasWrong(String what) {
        machine.engine().fail(Outcome.Kind.UNSUPPORTED, what);
    }

    long size() {
        return machine.config.options().heap();
    }

    /**
     * Memory is short (the heap is full, or an OutOfMemoryError is about to be thrown for any reason): a collection
     * that clears soft references too, as the JVM guarantees before the error. What it cleared goes to the run's
     * Reference Handler, which is guest code, called here.
     */
    void pressure(Ctx ctx) {
        if (machine.config.options().gc() < 0 || collecting || machine.engine().over() || machine.initialising(ctx)) {
            return;
        }
        Object[] cleared = collect(ctx, true);
        if (cleared != null && cleared.length > 0) {
            guestGc(ctx, "handOff", cleared);
        }
        finalizers(ctx);
    }

    /** Before an allocation of the program's: it may fail, as the JVM's may, with {@code OutOfMemoryError}. */
    void allocation(Ctx ctx, int siteId) {
        Site site = machine.site(siteId);
        if (machine.faults.fault(ctx, Fault.OUT_OF_MEMORY, "allocation of " + site.name() + " at " + site.where())) {
            pressure(ctx); // Whatever its cause, soft references are cleared before an OutOfMemoryError.
            throw (OutOfMemoryError) Faults.create(Fault.OUT_OF_MEMORY);
        }
    }
}

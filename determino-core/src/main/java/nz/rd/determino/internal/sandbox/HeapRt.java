package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Rt.ctx;

import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;

/**
 * Hooks for the run's heap: its own {@code java.lang.ref} (the referents kept by the machine), the points where a
 * collection may happen, and the run's own collector and finalizers ({@code Scenario.preciseGc}).
 */
public final class HeapRt {
    private HeapRt() {}

    // ---- java.lang.ref: the run's own (determino.replace.java.lang.ref), its referents kept by the machine ----

    public static void referenceCreated(Object reference, Object referent, int kind, boolean queued) {
        Ctx c = ctx();
        Machine m = Machine.of(c);
        m.heap.created(c, reference, referent, kind, queued);
    }

    /** {@code Reference.reachabilityFence(object)}: what the thread did before it happens before a reference to it is cleared. */
    public static void reachabilityFence(Object object) {
        Ctx c = Engine.current();
        if (c != null && object != null) {
            Machine.of(c).heap.reachabilityFence(c, object);
        }
    }

    /** Whether the reference was made with a queue. */
    public static boolean referenceQueued(Object reference) {
        return Machine.of(ctx()).heap.gc.order(reference) != null;
    }

    /** The Reference Handler is about to enqueue what a collection cleared: it has seen what came before the clearing. */
    public static void referenceCleared(Object reference) {
        Ctx c = ctx();
        Machine m = Machine.of(c);
        m.acquire(c, m.heap.gc.order(reference));
    }

    public static Object referenceGet(Object reference) {
        Ctx c = ctx();
        Machine.of(c).heap.touchesReferent(c, reference, "get", false);
        return Machine.of(c).heap.gc.get(reference);
    }

    public static boolean referenceRefersTo(Object reference, Object obj) {
        Ctx c = ctx();
        Machine.of(c).heap.touchesReferent(c, reference, "refersTo", false);
        return Machine.of(c).heap.gc.get(reference) == obj;
    }

    public static void referenceClear(Object reference) {
        Ctx c = ctx();
        Machine.of(c).heap.touchesReferent(c, reference, "clear", true);
        Machine.of(c).heap.gc.clear(reference);
    }

    /** Where a collection may (at an allocation) or must ({@code System.gc()}) happen: what it cleared, or null. */
    public static Object[] gcPoint(boolean forced) {
        Ctx c = Engine.current();
        return c == null ? null : Machine.of(c).heap.gcPoint(c, forced);
    }

    // ---- the run's own collector (Scenario.preciseGc): emitted only for a program rewritten for it ----

    private static Collector collector(Ctx c) {
        return c == null ? null : Machine.of(c).heap.collector;
    }

    public static void gcEnter() {
        Ctx c = Engine.current();
        Collector k = collector(c);
        if (k != null) {
            k.enter(c.id(), null);
        }
    }

    public static void gcExit() {
        Ctx c = Engine.current();
        Collector k = collector(c);
        if (k != null) {
            k.exit(c.id());
        }
    }

    public static void gcLocal(Object v, int slot) {
        Ctx c = Engine.current();
        Collector k = collector(c);
        if (k != null) {
            k.local(c.id(), slot, v);
        }
    }

    public static void gcSaw(Object v) {
        Ctx c = Engine.current();
        Collector k = collector(c);
        if (k != null) {
            k.saw(c.id(), v);
        }
    }

    public static void gcAllocate(Class<?> type) {
        Ctx c = Engine.current();
        Collector k = collector(c);
        if (k != null) {
            k.allocate(c, type);
        }
    }

    public static void gcArray(Object array) {
        Ctx c = Engine.current();
        Collector k = collector(c);
        if (k != null) {
            k.array(c, array);
        }
    }

    /** What {@code Runtime.maxMemory()} says for a run whose heap has no size: a JVM's default on its host, a quarter. */
    private static final long MAX_HEAP = ManagementBeans.MEMORY_BYTES / 4;

    /**
     * {@code Runtime.freeMemory()} and its kin: the modelled heap's, if the scenario gave it a size; else those of a
     * JVM of default size on the run's host, with in use what the run's collector knows of (nothing, without one). Not
     * the host JVM's, which differ from run to run.
     */
    public static long gcMemory(Runtime runtime, int which) {
        Ctx c = Engine.current();
        Collector k = collector(c);
        if (c == null) {
            return which == 0 ? runtime.freeMemory() : which == 1 ? runtime.totalMemory() : runtime.maxMemory();
        }
        long used = k == null ? 0 : k.used();
        long heap = k == null ? 0 : Machine.of(c).heap.size();
        if (heap <= 0) {
            long total = Math.min(MAX_HEAP, Math.max(MAX_HEAP / 16, 2 * used));
            return which == 0 ? Math.max(0, total - used) : which == 1 ? total : MAX_HEAP;
        }
        return which == 0 ? Math.max(0, heap - used) : heap;
    }

    public static void gcStatement() {
        Ctx c = Engine.current();
        Collector k = collector(c);
        if (k != null) {
            k.statement(c.id());
        }
    }

    /** At the end of a constructor of a class with a finalizer. */
    public static void constructed(Object o) {
        Ctx c = Engine.current();
        Collector k = collector(c);
        if (k != null) {
            k.constructed(c, o);
        }
    }

    /** The run's Finalizer thread: runs a dead object's finalizer (renamed by the rewriter), on that thread, in the run. */
    public static void finalizerInvoke(Object o) throws Throwable {
        java.lang.reflect.Method m = o == null ? null : Collector.FINALIZER.get(o.getClass());
        if (m != null) {
            Ctx c = ctx();
            collector(c).finalizes(c, o);
            try {
                m.invoke(o);
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }

    /** The finalizer returned (or threw): whether the object lives now is the program's business alone. */
    public static void finalizerDone(Object o) {
        Collector k = collector(Engine.current());
        if (k != null) {
            k.finalizerDone(o);
        }
    }
}

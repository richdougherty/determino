package determino.replace.java.lang.ref;

import nz.rd.determino.internal.sandbox.HeapRt;
import nz.rd.determino.internal.sandbox.Rt;

/**
 * The sandbox's garbage collections, inside the guest: where one may happen (allocation sites,
 * with GC enabled) and {@code System.gc()}, the "Reference Handler" thread that enqueues what a
 * collection cleared, and the "Finalizer" thread that runs what it found finalizable.
 */
public final class DeterminoGc {
    private DeterminoGc() {}

    private static final Object lock = new Object();
    private static Reference<?> pending;
    private static Thread handler;

    /** At an allocation: maybe a collection happens here (the scheduler decides). */
    public static void point() {
        Object[] cleared = HeapRt.gcPoint(false);
        if (cleared != null && cleared.length > 0) { // Else no call: one given an array has the thread's stores to arrays go to memory.
            handOff(cleared);
        }
    }

    /** {@code System.gc()}: a collection happens now. */
    public static void collect() {
        handOff(HeapRt.gcPoint(true));
    }

    /** What a collection cleared, for the Reference Handler to enqueue. Also called by the sandbox itself. */
    public static void handOff(Object[] cleared) {
        if (cleared == null || cleared.length == 0) {
            return;
        }
        synchronized (lock) {
            for (Object o : cleared) {
                Reference<?> r = (Reference<?>) o;
                if (HeapRt.referenceQueued(r)) { // Not its field: this thread may not see what the one that made it wrote.
                    r.pendingNext = pending;
                    pending = r;
                }
            }
            if (pending != null && handler == null) {
                handler = new Thread(systemGroup(), DeterminoGc::handle, "Reference Handler"); // As the JVM's.
                handler.setDaemon(true);
                handler.setPriority(Thread.MAX_PRIORITY);
                handler.start();
            }
            lock.notifyAll();
        }
    }

    /** The JVM's "system" group, the top one: where its Reference Handler and Finalizer threads are. */
    private static ThreadGroup systemGroup() {
        ThreadGroup g = Thread.currentThread().getThreadGroup();
        while (g.getParent() != null) {
            g = g.getParent();
        }
        return g;
    }

    private static void handle() {
        for (; ; ) {
            Reference<?> r;
            synchronized (lock) {
                while (pending == null) {
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        // Like the JVM's: keep going.
                    }
                }
                r = pending;
                pending = r.pendingNext;
                r.pendingNext = null;
            }
            HeapRt.referenceCleared(r);
            r.queue.enqueue(r);
            r = null; // Like the JVM's Reference Handler: not holding it while it waits.
        }
    }

    // ---- finalization: the sandbox's Finalizer thread, like the JVM's own ----

    private static final Object finalizeLock = new Object();
    private static final java.util.ArrayDeque<Object> toFinalize = new java.util.ArrayDeque<>();
    /** The object whose finalizer is running: runFinalization waits for it too, or returns early. */
    private static boolean finalizing;

    private static Thread finalizer;

    /** Objects a collection found dead with unfired finalizers: each is finalized exactly once. */
    public static void finalizeHandOff(Object[] objects) {
        if (objects == null || objects.length == 0) {
            return;
        }
        synchronized (finalizeLock) {
            for (Object o : objects) {
                toFinalize.add(o);
            }
            if (finalizer == null) {
                finalizer = new Thread(systemGroup(), DeterminoGc::finalizeLoop, "Finalizer"); // As the JVM's.
                finalizer.setDaemon(true);
                finalizer.setPriority(Thread.MAX_PRIORITY - 2);
                finalizer.start();
            }
            finalizeLock.notifyAll();
        }
    }

    private static void finalizeLoop() {
        for (; ; ) {
            Object o;
            synchronized (finalizeLock) {
                while (toFinalize.isEmpty()) {
                    try {
                        finalizeLock.wait();
                    } catch (InterruptedException e) {
                        // Like the JVM's: keep going.
                    }
                }
                o = toFinalize.poll();
                finalizing = true;
            }
            try {
                HeapRt.finalizerInvoke(o); // The renamed finalize(), on this thread, under the scheduler.
            } catch (Throwable t) {
                // An exception in a finalizer is ignored, as the JVM's does. Not the end of the run, which unwinds this
                // way.
                if (Rt.over() && t instanceof Error end) {
                    throw end;
                }
            }
            HeapRt.finalizerDone(o);
            o = null; // Like the JVM's Finalizer thread: a finalized object dies with its finalizer, not with this
            // frame's slot.
            synchronized (finalizeLock) {
                finalizing = false;
                finalizeLock.notifyAll();
            }
        }
    }

    /** {@code System.runFinalization()}: best-effort wait for everything handed over, as the JDK's. */
    public static void runFinalization() {
        long deadline = System.nanoTime() + 100_000_000L; // 100ms of virtual time is plenty.
        synchronized (finalizeLock) {
            while (!toFinalize.isEmpty() || finalizing) {
                if (System.nanoTime() > deadline) {
                    return; // Stuck finalizers are the program's own bug; don't hang here forever.
                }
                try {
                    finalizeLock.wait(1);
                } catch (InterruptedException e) {
                    // Like the JDK's best effort: return rather than insist.
                    return;
                }
            }
        }
    }
}

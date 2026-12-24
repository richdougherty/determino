package examples.gc;

import java.lang.ref.Cleaner;
import java.lang.ref.WeakReference;

/**
 * Finalization, cut down from the shape a decade of libraries shipped: JDK 8's
 * {@code FileInputStream.finalize()} (and {@code FileOutputStream}, {@code ZipFile}, JDBC wrappers
 * such as commons-dbcp's {@code PoolableConnection}) all did the same — {@code finalize() { close(); }},
 * so a caller that forgets {@code close()} still gives the resource back. Against the sandbox's
 * collector the finalizer runs exactly once, on the sandbox's own Finalizer thread, and only the
 * finalizer itself keeps the object alive meanwhile.
 */
public final class Finalize {
    private Finalize() {}

    /** Resources given back (the first close of each); every call to {@code close()} whatsoever. */
    static int closed;
    static int calls;

    /** JDK 8's FileInputStream shape: an idempotent close, and finalize() calling it. */
    @SuppressWarnings("removal")
    static class Resource {
        boolean closedIt;

        void close() {
            calls++;
            if (closedIt) {
                return;
            }
            closedIt = true;
            closed++;
        }

        @Override
        protected void finalize() {
            close();
        }
    }

    /** A finalizer that resurrects, as {@code ObjectInputStream}'s did to block GC of its peers. */
    @SuppressWarnings("removal")
    static final class Resurrector extends Resource {
        static Resurrector saved;

        @Override
        protected void finalize() {
            close();
            saved = this; // The object is reachable again: it outlives its own finalizer.
        }
    }

    static String order = "";
    static final Cleaner CLEANER = Cleaner.create();

    /** Both a finalizer and a cleaner on one object: the spec runs the finalizer first. */
    @SuppressWarnings("removal")
    static final class Both extends Resource {
        Both() {
            CLEANER.register(this, () -> mark("c"));
        }

        @Override
        protected void finalize() {
            close();
            mark("f");
        }
    }

    static synchronized void mark(String who) {
        order += who;
    }

    /**
     * {@code DROPPED}: the finalizer gives the resource back. {@code CLOSED}: the caller already
     * did, so the finalizer runs and finds nothing to do.
     */
    public static String closed(String variant) {
        closed = calls = 0;
        if (variant.equals("CLOSED")) {
            closeAndDrop();
            System.gc();
            System.runFinalization();
            return closed == 1 && calls == 2 ? "closed once, finalizer idle" : "closed=" + closed + " calls=" + calls;
        }
        new Resource();
        System.gc();
        System.runFinalization();
        return closed == 1 ? "finalizer closed it" : "closed=" + closed;
    }

    private static void closeAndDrop() {
        Resource r = new Resource();
        r.close(); // This frame returns, and the resource goes with it.
    }

    /** A finalizer runs at most once, however many collections find the object dead again. */
    public static String once() {
        closed = calls = 0;
        new Resource();
        new Resource();
        System.gc();
        System.runFinalization();
        System.gc(); // A second collection of the same (finalized, still unheld) objects.
        System.runFinalization();
        return closed == 2 && calls == 2 ? "both finalized once" : "closed=" + closed + " calls=" + calls;
    }

    /** A resurrecting finalizer: the object survives, and is never finalized twice. */
    public static String resurrected() throws InterruptedException {
        closed = calls = 0;
        new Resurrector();
        System.gc();
        System.runFinalization();
        boolean alive = Resurrector.saved != null;
        int first = closed;
        Resurrector.saved = null; // Dropped again: freed for good, without a second finalizer.
        System.gc();
        System.runFinalization();
        return (alive ? "resurrected" : "lost") + ", finalized " + first + (closed == first ? " once" : " twice");
    }

    /** A finalizer and a cleaner on one object: the finalizer runs first, the cleaner after the real death. */
    public static String beforeCleaner() throws InterruptedException {
        closed = calls = 0;
        order = "";
        new Both();
        System.gc(); // Discovery: the finalizer runs; the cleaner's phantom stays pending.
        System.runFinalization();
        System.gc(); // Real death: the phantom clears, the cleaner runs.
        for (int i = 0; i < 100 && order.length() < 2; i++) {
            Thread.sleep(1);
        }
        return order.equals("fc") ? "finalizer before cleaner" : "order " + order;
    }

    // ---- a weak reference and a finalizer on the same object ----

    static WeakReference<Resource> weak;

    /** A weak reference to a finalizable object clears at discovery, while the object awaits its finalizer. */
    public static String weakClearedWhileFinalizerPending() {
        closed = calls = 0;
        weak = weakOf(new Resource());
        System.gc();
        boolean cleared = weak.get() == null;
        System.runFinalization();
        return (cleared ? "weak cleared" : "weak kept") + (closed == 1 ? ", finalized" : ", closed=" + closed);
    }

    private static WeakReference<Resource> weakOf(Resource r) {
        return new WeakReference<>(r);
    }
}

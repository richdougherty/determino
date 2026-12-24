package examples.gc;

import java.lang.ref.Cleaner;
import java.lang.ref.PhantomReference;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.SoftReference;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.WeakHashMap;

/** References, queues and cleaners, against the sandbox's garbage collector. */
public final class References {
    private References() {}

    static Object held;

    /**
     * A weak reference to an object nothing else holds, then {@code System.gc()}. What the dropped
     * local was is decided by a returning helper's frame, not by a {@code = null} store: the host's
     * JIT is free to eliminate such a dead store, and then the object outlives it (see the precise
     * collector, which never asks the host).
     */
    public static String dropped() {
        WeakReference<Object> r = droppedRef();
        System.gc();
        return r.get() == null ? "cleared" : "kept";
    }

    private static WeakReference<Object> droppedRef() {
        Object o = new Object();
        return new WeakReference<>(o);
    }

    /** The same, but the object is still held by a static field. */
    public static String reachable() {
        held = new Object();
        WeakReference<Object> r = new WeakReference<>(held);
        System.gc();
        return r.get() == held ? "kept" : "cleared";
    }

    /** Weakly reachable only through another weakly reachable object: both go, together. */
    public static String chain() {
        WeakReference<?>[] both = chained();
        System.gc();
        return (both[1].get() == null ? "outer cleared" : "outer kept") + ", "
                + (both[0].get() == null ? "inner cleared" : "inner kept");
    }

    private static WeakReference<?>[] chained() {
        Object[] outer = {new Object()};
        WeakReference<Object> inner = new WeakReference<>(outer[0]);
        WeakReference<Object[]> r = new WeakReference<>(outer);
        return new WeakReference<?>[] {inner, r};
    }

    /** A cleared reference is enqueued, by the Reference Handler thread: {@code remove} waits for it. */
    public static String queued() throws InterruptedException {
        ReferenceQueue<Object> q = new ReferenceQueue<>();
        Reference<?>[] both = queued(q);
        System.gc();
        Reference<?> first = q.remove(1000);
        Reference<?> second = q.remove(1000);
        boolean ok = (first == both[0] && second == both[1]) || (first == both[1] && second == both[0]);
        return ok ? "both enqueued" : "got " + first + ", " + second;
    }

    private static Reference<?>[] queued(ReferenceQueue<Object> q) {
        Object o = new Object();
        return new Reference<?>[] {new WeakReference<>(o, q), new PhantomReference<>(o, q)};
    }

    /** A soft reference survives {@code System.gc()}: only memory pressure clears it. */
    public static String soft() {
        SoftReference<Object> r = new SoftReference<>(new Object());
        System.gc();
        return r.get() == null ? "cleared" : "kept";
    }

    // ---- a cache that forgets ----

    record Key(int id) {}

    /**
     * A {@code WeakHashMap} cache whose keys nobody holds: correct only until a collection.
     * {@code FIXED} holds the key while it's in use.
     */
    public static String cache(String variant) {
        Map<Key, String> cache = new WeakHashMap<>();
        Key key = variant.equals("FIXED") ? heldKey(cache) : null;
        if (key == null) {
            forgottenKey(cache); // BUG: the key dies with the helper's frame.
        }
        StringBuilder work = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            work.append(i); // Allocates: a collection may happen.
        }
        String v = cache.get(new Key(1));
        Reference.reachabilityFence(key);
        return v == null ? "entry vanished" : "hit";
    }

    private static Key heldKey(Map<Key, String> cache) {
        Key key = new Key(1);
        cache.put(key, "value");
        return key;
    }

    private static void forgottenKey(Map<Key, String> cache) {
        cache.put(new Key(1), "value");
    }

    // ---- a cleaner that never runs ----

    static final Cleaner CLEANER = Cleaner.create();
    static volatile int closed;

    static final class Resource {
        Resource(boolean captureSelf) {
            if (captureSelf) {
                // The action holds the resource, so it's always reachable and never cleaned.
                CLEANER.register(this, () -> close(this));
            } else {
                CLEANER.register(this, References::closeOne);
            }
        }

        static void close(Resource r) {
            closeOne();
        }
    }

    static void closeOne() {
        closed++;
    }

    /** A resource dropped and collected: its cleaner action runs, on the cleaner's thread. */
    public static String cleaned(String variant) throws InterruptedException {
        closed = 0;
        new Resource(variant.equals("CAPTURES_SELF"));
        System.gc();
        for (int i = 0; i < 100 && closed == 0; i++) {
            Thread.sleep(1);
        }
        return closed == 1 ? "cleaned" : "never cleaned";
    }

    private static Object strong = new Object();
    private static String got = "";

    /** A thread asks a weak reference for its object, about when the only strong one goes and there is a collection. */
    public static String askedAsItGoes() throws InterruptedException {
        java.lang.ref.WeakReference<Object> weak = new java.lang.ref.WeakReference<>(strong);
        Thread other = new Thread(() -> got = weak.get() == null ? "cleared" : "there");
        other.start();
        strong = null;
        System.gc();
        other.join();
        return got;
    }
}

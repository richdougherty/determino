package examples.gc;

import java.lang.ref.WeakReference;
import java.util.Spliterator;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Objects the guest is shown by host code that holds them where the precise collector can't see
 * (a JDK singleton in an uninstrumented static, a non-capturing lambda cached by its call site),
 * and constructor arguments with a branch between {@code NEW} and {@code <init>}.
 */
public final class HostHeld {
    private HostHeld() {}

    /** {@code Runtime.getRuntime()} before and after a collection that frees the guest's only view of it. */
    public static String runtime() {
        int a = Runtime.getRuntime().availableProcessors();
        System.gc();
        int b = Runtime.getRuntime().availableProcessors();
        return a == b ? "same" : a + " then " + b;
    }

    /** A non-capturing lambda, evaluated again after a collection freed the first evaluation. */
    public static String lambda() {
        Runnable first = make();
        int h = System.identityHashCode(first);
        first = null;
        System.gc();
        Runnable again = make();
        again.run();
        return System.identityHashCode(again) == h ? "same lambda" : "new lambda";
    }

    private static Runnable make() {
        return () -> { };
    }

    /**
     * A weak reference to a host-held object: the collector can't see the host's edge, clears the
     * reference, and when the guest is shown the object again the run fails rather than go on with
     * a cleared reference to a live object.
     */
    public static String weakToHostHeld() {
        WeakReference<Runtime> r = new WeakReference<>(Runtime.getRuntime());
        System.gc();
        Runtime.getRuntime().availableProcessors();
        return r.get() == null ? "cleared" : "kept";
    }

    /** {@code ConcurrentHashMap.values().spliterator()}: {@code new X(c ? a : b)} in JDK code (a surrogate). */
    public static String spliterator() {
        ConcurrentHashMap<Integer, Integer> m = new ConcurrentHashMap<>();
        m.put(1, 2);
        Spliterator<Integer> s = m.values().spliterator();
        int[] seen = new int[1];
        s.tryAdvance(v -> seen[0] = v);
        return "saw " + seen[0];
    }

    /** The same shape in guest code: a branch between the {@code NEW} and its constructor. */
    public static String branchInConstructorArgs(boolean c) {
        StringBuilder sb = new StringBuilder(c ? 4 : 8);
        System.gc();
        return new StringBuilder(c ? "yes" : "no").append(sb.length()).toString();
    }
}

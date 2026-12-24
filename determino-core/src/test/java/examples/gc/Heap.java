package examples.gc;

import java.lang.ref.SoftReference;
import java.lang.ref.WeakReference;

/** The heap against the sandbox's precise collector: exhaustion, soft references, reclamation. */
public final class Heap {
    private Heap() {}

    static final int CHUNK = 64 * 1024;

    /**
     * A leak: allocations nobody drops, until the heap runs out. Soft references are cleared
     * first, as the JVM guarantees before an {@code OutOfMemoryError}, and the allocations that
     * fit are a property of the heap, not of the schedule: the same every seed.
     */
    public static String exhaust() {
        SoftReference<byte[]> soft = new SoftReference<>(new byte[CHUNK]);
        Object[] keep = new Object[128];
        int kept = 0;
        try {
            while (kept < keep.length) {
                keep[kept] = new byte[CHUNK];
                kept++;
            }
        } catch (OutOfMemoryError e) {
            return (soft.get() == null ? "soft cleared" : "soft kept") + ", kept " + kept;
        }
        return "never exhausted";
    }

    /**
     * What only a finished method's locals held is garbage: its frame is gone, so the next
     * collection reclaims it (the host's collector may keep it alive in a dead frame slot).
     */
    public static String reclaimed() {
        WeakReference<byte[]> r = heldLocally();
        System.gc();
        return r.get() == null ? "reclaimed" : "held";
    }

    private static WeakReference<byte[]> heldLocally() {
        byte[] b = new byte[CHUNK];
        WeakReference<byte[]> r = new WeakReference<>(b);
        b = null; // Even though the slot is in this frame: the collection comes after it returns.
        return r;
    }

    /**
     * A local past its last use, collected before its frame returns: the JLS lets an implementation
     * keep it (an interpreter's frame — the sandbox's default) or free it (a JIT that analyses
     * liveness — {@code GcLocals.LAST_USE}). Both are answers real JVMs give.
     */
    public static String deadLocal() {
        return deadLocalHeld().get() == null ? "cleared" : "kept";
    }

    private static WeakReference<byte[]> deadLocalHeld() {
        byte[] b = new byte[CHUNK];
        WeakReference<byte[]> r = new WeakReference<>(b);
        sink(b.length); // b's last read: from here, nothing names it but its frame's slot.
        System.gc();
        return r;
    }

    static int sink(int n) {
        return n;
    }

    /** The heap through {@code Runtime}: the modelled one under heapBytes (16-byte header, 8-byte alignment). */
    public static String memory() {
        Runtime rt = Runtime.getRuntime();
        byte[] warm = new byte[CHUNK]; // The first allocation loads the GC's own machinery: warm it up first.
        long free = rt.freeMemory();
        byte[] held = new byte[CHUNK];
        long after = rt.freeMemory();
        return after < free ? "free shrank by " + (free - after) : "free " + free + " -> " + after;
    }

    static final class Chunk {
        byte[] payload = new byte[CHUNK];
    }

    /**
     * An {@code OutOfMemoryError} the scheduler injects: whatever caused it, the JVM guarantees
     * soft references are cleared first. The fault lands on a {@code new Chunk} of this class, so
     * the soft referent's own allocation isn't the one that fails.
     */
    public static String injectedOom() {
        SoftReference<byte[]> soft = new SoftReference<>(new byte[CHUNK]);
        try {
            for (int i = 0; i < 8; i++) {
                new Chunk(); // Dropped at once; the injected OOME strikes one of these.
            }
            return "never failed";
        } catch (OutOfMemoryError e) {
            return (soft.get() == null ? "soft cleared" : "soft kept") + ", caught";
        }
    }
}

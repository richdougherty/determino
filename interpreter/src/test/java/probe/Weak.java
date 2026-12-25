package probe;

import java.lang.ref.WeakReference;

/** A collection may clear a weak reference to an object nothing else holds, and never one to an object that is held. */
public class Weak {
    static Object held;

    public static Object run() {
        held = new Object();
        WeakReference<Object> dropped = new WeakReference<>(new Object());
        WeakReference<Object> kept = new WeakReference<>(held);
        System.gc();
        return (dropped.get() == null ? "cleared" : "kept") + "," + (kept.get() == null ? "cleared" : "kept");
    }
}

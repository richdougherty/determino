package determino.replace.java.lang.ref;

/** {@code java.lang.ref.WeakReference}: cleared at a sandbox GC once its referent is unreachable. */
public class WeakReference<T> extends Reference<T> {
    public WeakReference(T referent) {
        super(referent, null, WEAK);
    }

    public WeakReference(T referent, ReferenceQueue<? super T> q) {
        super(referent, q, WEAK);
    }
}

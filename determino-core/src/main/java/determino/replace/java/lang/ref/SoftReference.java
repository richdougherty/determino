package determino.replace.java.lang.ref;

/** {@code java.lang.ref.SoftReference}: cleared only at a sandbox GC under memory pressure. */
public class SoftReference<T> extends Reference<T> {
    public SoftReference(T referent) {
        super(referent, null, SOFT);
    }

    public SoftReference(T referent, ReferenceQueue<? super T> q) {
        super(referent, q, SOFT);
    }
}

package determino.replace.java.lang.ref;

/** {@code java.lang.ref.PhantomReference}: {@code get} is always null; enqueued once its referent is unreachable. */
public class PhantomReference<T> extends Reference<T> {
    public PhantomReference(T referent, ReferenceQueue<? super T> q) {
        super(referent, q, PHANTOM);
    }

    @Override
    public T get() {
        return null;
    }
}

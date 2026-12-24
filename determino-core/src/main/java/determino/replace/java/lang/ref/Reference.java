package determino.replace.java.lang.ref;

import nz.rd.determino.internal.sandbox.HeapRt;

/** {@code java.lang.ref.Reference}, with its referent held by the sandbox (see the package). */
public abstract class Reference<T> {
    static final int SOFT = 0;
    static final int WEAK = 1;
    static final int PHANTOM = 2;

    final ReferenceQueue<? super T> queue;
    /** Next on the queue while it's there (guarded by the queue's lock). */
    Reference<?> queueNext;
    /** On its queue now; and whether it ever was (a reference is enqueued at most once). */
    boolean inQueue;

    boolean wasEnqueued;
    /** Next in the Reference Handler's pending list (guarded by its lock). */
    Reference<?> pendingNext;

    Reference(T referent, ReferenceQueue<? super T> queue, int kind) {
        this.queue = queue;
        HeapRt.referenceCreated(this, referent, kind, queue != null);
    }

    @SuppressWarnings("unchecked")
    public T get() {
        return (T) HeapRt.referenceGet(this);
    }

    public final boolean refersTo(T obj) {
        return HeapRt.referenceRefersTo(this, obj);
    }

    public void clear() {
        HeapRt.referenceClear(this);
    }

    /** @deprecated as in the JDK */
    @Deprecated
    public boolean isEnqueued() {
        return queue != null && queue.contains(this);
    }

    public boolean enqueue() {
        HeapRt.referenceClear(this);
        return queue != null && queue.enqueue(this);
    }

    @Override
    protected Object clone() throws CloneNotSupportedException {
        throw new CloneNotSupportedException();
    }

    public static void reachabilityFence(Object ref) {
        HeapRt.reachabilityFence(ref); // Nothing to keep it for: the caller's frame does. What it orders is said there.
    }
}

package determino.replace.java.lang.ref;

/** {@code java.lang.ref.ReferenceQueue}: last in, first out, as the JDK's is. */
public class ReferenceQueue<T> {
    private final Object lock = new Object();
    private Reference<? extends T> head;

    public ReferenceQueue() {}

    @SuppressWarnings("unchecked")
    boolean enqueue(Reference<?> r) {
        synchronized (lock) {
            if (r.wasEnqueued || r.queue != this) {
                return false;
            }
            r.wasEnqueued = true;
            r.inQueue = true;
            r.queueNext = head;
            head = (Reference<? extends T>) r;
            lock.notifyAll();
            return true;
        }
    }

    boolean contains(Reference<?> r) {
        synchronized (lock) {
            return r.inQueue;
        }
    }

    @SuppressWarnings("unchecked")
    private Reference<? extends T> reallyPoll() {
        Reference<? extends T> r = head;
        if (r != null) {
            head = (Reference<? extends T>) r.queueNext;
            r.queueNext = null;
            r.inQueue = false;
        }
        return r;
    }

    public Reference<? extends T> poll() {
        synchronized (lock) {
            return reallyPoll();
        }
    }

    public Reference<? extends T> remove(long timeout) throws InterruptedException {
        if (timeout < 0) {
            throw new IllegalArgumentException("Negative timeout value");
        }
        synchronized (lock) {
            Reference<? extends T> r = reallyPoll();
            if (r != null) {
                return r;
            }
            long start = timeout == 0 ? 0 : System.nanoTime();
            for (; ; ) {
                lock.wait(timeout);
                r = reallyPoll();
                if (r != null) {
                    return r;
                }
                if (timeout != 0) {
                    long end = System.nanoTime();
                    timeout -= (end - start) / 1_000_000;
                    if (timeout <= 0) {
                        return null;
                    }
                    start = end;
                }
            }
        }
    }

    public Reference<? extends T> remove() throws InterruptedException {
        return remove(0);
    }
}

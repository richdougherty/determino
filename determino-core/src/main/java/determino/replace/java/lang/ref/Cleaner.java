package determino.replace.java.lang.ref;

import java.util.concurrent.ThreadFactory;

/**
 * {@code java.lang.ref.Cleaner}: phantom references to registered objects, and a daemon thread
 * that runs each one's action once the object is unreachable (or on {@code clean()}).
 */
public final class Cleaner {
    public interface Cleanable {
        void clean();
    }

    private final ReferenceQueue<Object> queue = new ReferenceQueue<>();
    /** Keeps registered cleanables (phantom references) alive until cleaned, as the JDK's list does. */
    private final java.util.Set<PhantomCleanable> live = new java.util.HashSet<>();

    private Cleaner(ThreadFactory factory) {
        Runnable loop = () -> {
            for (; ; ) {
                try {
                    ((PhantomCleanable) queue.remove()).clean();
                } catch (InterruptedException e) {
                    // Like the JDK's cleaner thread: keep going.
                } catch (Throwable t) {
                    // An action's exception is ignored, as the JDK does. Not the end of the run, which unwinds this
                    // way.
                    if (nz.rd.determino.internal.sandbox.Rt.over()) {
                        throw t;
                    }
                }
            }
        };
        Thread t = factory != null
                ? factory.newThread(loop)
                : new Thread(loop, "Cleaner-" + System.identityHashCode(this));
        t.setDaemon(true);
        nz.rd.determino.internal.sandbox.ThreadsRt.threadStart(t); // The run's own start, said outright.
    }

    private static Cleaner common;

    /** The JDK's own shared cleaner ({@code jdk.internal.ref.CleanerFactory.cleaner()}), for surrogate JDK code. */
    public static synchronized Cleaner common() {
        if (common == null) {
            common = new Cleaner(null);
        }
        return common;
    }

    public static Cleaner create() {
        return new Cleaner(null);
    }

    public static Cleaner create(ThreadFactory threadFactory) {
        java.util.Objects.requireNonNull(threadFactory, "threadFactory");
        return new Cleaner(threadFactory);
    }

    public Cleanable register(Object obj, Runnable action) {
        java.util.Objects.requireNonNull(obj, "obj");
        java.util.Objects.requireNonNull(action, "action");
        PhantomCleanable c = new PhantomCleanable(obj, action, queue, live);
        synchronized (live) {
            live.add(c);
        }
        return c;
    }

    private static final class PhantomCleanable extends PhantomReference<Object> implements Cleanable {
        private final java.util.Set<PhantomCleanable> live;
        private Runnable action;

        PhantomCleanable(
                Object referent, Runnable action, ReferenceQueue<Object> queue, java.util.Set<PhantomCleanable> live) {
            super(referent, queue);
            this.action = action;
            this.live = live;
        }

        @Override
        public void clean() {
            Runnable a;
            synchronized (live) {
                a = action;
                action = null;
                live.remove(this);
            }
            if (a != null) {
                clear();
                a.run();
            }
        }
    }
}

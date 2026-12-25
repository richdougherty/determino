package nz.rd.determino.internal.guest;

import determino.replace.java.lang.Thread;
import java.lang.Thread.UncaughtExceptionHandler;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicLong;

/**
 * {@code Thread.ofPlatform()}, {@code Thread.ofVirtual()} and their builders, inside the sandbox. The JDK's builders
 * are sealed and make their threads inside the JDK, out of the sandbox's sight. So the run has its own {@code
 * Thread.Builder} ({@link Thread.Builder}, a stand-in), the rewriter sends the two methods here, and these builders'
 * threads are plain {@code new Thread(...)} made in guest code (this class is loaded and rewritten in the sandbox like
 * library code, so {@code start()} and everything else are the sandbox's).
 *
 * <p>Virtual threads are the sandbox's ordinary threads of a class of their own ({@link Virtual}): daemon, as virtual
 * threads are, and {@code isVirtual()} in the program's code. The run mounts each on one of a few carriers and pins it
 * there as the scenario's JDK would ({@code Sandbox.virtualThreads}). Thread names, daemon status, priority, group and uncaught-exception handler are as the JDK's builders give
 * them, and so is {@code inheritInheritableThreadLocals}; stack size is accepted and ignored.
 */
public final class ThreadBuilders {
    private ThreadBuilders() {}

    public static Thread.Builder.OfPlatform ofPlatform() {
        return new Platform();
    }

    public static Thread.Builder.OfVirtual ofVirtual() {
        return new OfVirtual();
    }

    public static java.lang.Thread startVirtualThread(Runnable task) {
        return ofVirtual().start(task);
    }

    /** A builder's settings. */
    private static final class Config {
        final boolean virtual;
        String name;
        long counter = -1;
        boolean daemonSet;
        boolean daemon;
        int priority;
        ThreadGroup group;
        UncaughtExceptionHandler handler;
        boolean inherit = true;
        long stackSize;

        Config(boolean virtual) {
            this.virtual = virtual;
        }

        Config copy() {
            Config c = new Config(virtual);
            c.name = name;
            c.counter = counter;
            c.daemonSet = daemonSet;
            c.daemon = daemon;
            c.priority = priority;
            c.group = group;
            c.handler = handler;
            c.inherit = inherit;
            c.stackSize = stackSize;
            return c;
        }

        /** The next thread's name: the name, the prefix and the counter (which then moves on), or null. */
        synchronized String nextName() {
            if (name == null) {
                return null;
            }
            return counter < 0 ? name : name + counter++;
        }
    }

    /** What both kinds of builder do, each setting returning the builder, {@code B}. */
    private abstract static class Base<B> {
        final Config c;

        Base(boolean virtual) {
            c = new Config(virtual);
        }

        abstract B self();

        public B name(String name) {
            c.name = java.util.Objects.requireNonNull(name);
            c.counter = -1;
            return self();
        }

        public B name(String prefix, long start) {
            if (start < 0) {
                throw new IllegalArgumentException("'start' is negative");
            }
            c.name = java.util.Objects.requireNonNull(prefix);
            c.counter = start;
            return self();
        }

        public B inheritInheritableThreadLocals(boolean inherit) {
            c.inherit = inherit;
            return self();
        }

        public B uncaughtExceptionHandler(UncaughtExceptionHandler handler) {
            c.handler = java.util.Objects.requireNonNull(handler);
            return self();
        }

        public java.lang.Thread unstarted(Runnable task) {
            return make(c, java.util.Objects.requireNonNull(task));
        }

        public java.lang.Thread start(Runnable task) {
            java.lang.Thread t = unstarted(task);
            t.start();
            return t;
        }

        /** As the JDK's: the factory takes the builder's settings now, and names threads from its own counter. */
        public ThreadFactory factory() {
            Config now = c.copy();
            AtomicLong next = new AtomicLong(now.counter);
            return task -> {
                Config each = now.copy();
                if (now.counter >= 0) {
                    each.counter = next.getAndIncrement();
                }
                return make(each, java.util.Objects.requireNonNull(task));
            };
        }
    }

    private static final class Platform extends Base<Thread.Builder.OfPlatform> implements Thread.Builder.OfPlatform {
        Platform() {
            super(false);
        }

        @Override
        Thread.Builder.OfPlatform self() {
            return this;
        }

        @Override
        public Thread.Builder.OfPlatform group(ThreadGroup group) {
            c.group = java.util.Objects.requireNonNull(group);
            return this;
        }

        @Override
        public Thread.Builder.OfPlatform daemon(boolean on) {
            c.daemonSet = true;
            c.daemon = on;
            return this;
        }

        @Override
        public Thread.Builder.OfPlatform priority(int priority) {
            if (priority < java.lang.Thread.MIN_PRIORITY || priority > java.lang.Thread.MAX_PRIORITY) {
                throw new IllegalArgumentException();
            }
            c.priority = priority;
            return this;
        }

        @Override
        public Thread.Builder.OfPlatform stackSize(long stackSize) {
            if (stackSize < 0) {
                throw new IllegalArgumentException();
            }
            c.stackSize = stackSize;
            return this;
        }
    }

    private static final class OfVirtual extends Base<Thread.Builder.OfVirtual> implements Thread.Builder.OfVirtual {
        OfVirtual() {
            super(true);
        }

        @Override
        Thread.Builder.OfVirtual self() {
            return this;
        }
    }

    /**
     * A virtual thread: the run's thread like any other, of this class so that the run knows it is one (it runs only
     * mounted on a carrier) and so does {@code isVirtual()}.
     */
    static final class Virtual extends java.lang.Thread {
        Virtual(ThreadGroup group, Runnable task, String name) {
            super(group, task, name);
        }

        Virtual(ThreadGroup group, Runnable task, String name, boolean inherit) {
            super(group, task, name, 0, inherit);
        }

        /** As the JDK's (a log line's), less the carrier, which the run doesn't name. */
        @Override
        public String toString() {
            State state = this == java.lang.Thread.currentThread() ? State.RUNNABLE : getState();
            return "VirtualThread[#" + threadId() + (getName().isEmpty() ? "" : "," + getName()) + "]/"
                    + state.toString().toLowerCase(java.util.Locale.ROOT);
        }
    }

    private static java.lang.Thread make(Config c, Runnable task) {
        String name = c.nextName();
        // An unnamed virtual thread's name is empty; an unnamed platform thread's is the next "Thread-N" of the run's,
        // as new java.lang.Thread()'s is.
        java.lang.Thread t = c.virtual
                ? c.inherit
                        ? new Virtual(c.group, task, name == null ? "" : name)
                        : new Virtual(c.group, task, name == null ? "" : name, false)
                : c.inherit
                        ? new java.lang.Thread(
                                c.group,
                                task,
                                name == null ? nz.rd.determino.internal.sandbox.ThreadsRt.nextThreadName() : name,
                                c.stackSize)
                        : new java.lang.Thread(
                                c.group,
                                task,
                                name == null ? nz.rd.determino.internal.sandbox.ThreadsRt.nextThreadName() : name,
                                c.stackSize,
                                false);
        if (c.virtual) {
            t.setDaemon(true);
        } else if (c.daemonSet) {
            t.setDaemon(c.daemon);
        }
        if (c.priority != 0) {
            t.setPriority(c.priority);
        }
        if (c.handler != null) {
            t.setUncaughtExceptionHandler(c.handler);
        }
        return t;
    }
}

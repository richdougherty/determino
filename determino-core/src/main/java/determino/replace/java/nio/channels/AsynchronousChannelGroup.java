package determino.replace.java.nio.channels;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * The guest's {@code java.nio.channels.AsynchronousChannelGroup} in the sandbox: where its channels' completion
 * handlers run. The default group's handlers run on the thread that did the I/O (a daemon thread of the run's, one per
 * operation, as a cached pool's would be); a fixed group's on its {@code nThreads} threads, made by its factory, in
 * any order; a group of an executor's on that executor. Written as a program is: its threads, monitors and waits are
 * the run's.
 */
public class AsynchronousChannelGroup {
    private final ExecutorService executor;
    private final ThreadFactory factory;
    private final int fixed;
    private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
    private final List<Thread> workers = new ArrayList<>();
    private final List<Object> channels = new ArrayList<>();
    private boolean shutdown;
    private boolean terminated;

    private AsynchronousChannelGroup(ExecutorService executor, ThreadFactory factory, int fixed) {
        this.executor = executor;
        this.factory = factory;
        this.fixed = fixed;
        for (int i = 0; i < fixed; i++) {
            Thread t = factory.newThread(this::work);
            if (t == null) {
                throw new IllegalStateException("the thread factory made no thread");
            }
            workers.add(t);
            t.start();
        }
    }

    protected AsynchronousChannelGroup(java.nio.channels.spi.AsynchronousChannelProvider provider) {
        this(null, null, 0);
    }

    private static AsynchronousChannelGroup defaultGroup;

    /** The group a channel opened without one belongs to (the JDK's system-wide default group). */
    static synchronized AsynchronousChannelGroup orDefault(AsynchronousChannelGroup group) {
        if (group != null) {
            return group;
        }
        if (defaultGroup == null) {
            defaultGroup = new AsynchronousChannelGroup(null, null, 0);
        }
        return defaultGroup;
    }

    public static AsynchronousChannelGroup withFixedThreadPool(int nThreads, ThreadFactory threadFactory)
            throws IOException {
        if (nThreads <= 0) {
            throw new IllegalArgumentException("'nThreads' must be > 0");
        }
        java.util.Objects.requireNonNull(threadFactory, "threadFactory");
        return new AsynchronousChannelGroup(null, threadFactory, nThreads);
    }

    public static AsynchronousChannelGroup withCachedThreadPool(ExecutorService executor, int initialSize)
            throws IOException {
        return withThreadPool(executor);
    }

    public static AsynchronousChannelGroup withThreadPool(ExecutorService executor) throws IOException {
        java.util.Objects.requireNonNull(executor, "executor");
        return new AsynchronousChannelGroup(executor, null, 0);
    }

    /** Not modelled: the sandbox's channels have no provider. */
    public final java.nio.channels.spi.AsynchronousChannelProvider provider() {
        return null;
    }

    /** A completion, to run where this group runs its handlers. */
    void complete(Runnable completion) {
        if (executor != null) {
            executor.execute(completion);
        } else if (fixed == 0) {
            completion.run(); // The default group: on the thread that did the I/O, one of the group's own.
        } else {
            synchronized (this) {
                tasks.add(completion);
                notifyAll();
            }
        }
    }

    private void work() {
        for (; ; ) {
            Runnable task;
            synchronized (this) {
                while (tasks.isEmpty()) {
                    if (terminated) {
                        return;
                    }
                    try {
                        wait();
                    } catch (InterruptedException e) {
                        // A pool thread: keep going.
                    }
                }
                task = tasks.poll();
            }
            task.run();
        }
    }

    /** A channel opened in this group: refused once it is shut down. */
    synchronized void opened(Object channel) {
        if (shutdown) {
            throw new java.nio.channels.ShutdownChannelGroupException();
        }
        channels.add(channel);
    }

    synchronized void closed(Object channel) {
        channels.remove(channel);
        if (shutdown && channels.isEmpty()) {
            terminate();
        }
    }

    private void terminate() {
        if (!terminated) {
            terminated = true;
            notifyAll();
            if (executor != null) {
                executor.shutdown();
            }
        }
    }

    public final synchronized boolean isShutdown() {
        return shutdown;
    }

    public final synchronized boolean isTerminated() {
        return terminated;
    }

    public synchronized void shutdown() {
        shutdown = true;
        if (channels.isEmpty()) {
            terminate();
        }
    }

    public void shutdownNow() throws IOException {
        List<Object> open;
        synchronized (this) {
            shutdown = true;
            open = new ArrayList<>(channels);
        }
        for (Object c : open) {
            ((java.nio.channels.Channel) c).close();
        }
        synchronized (this) {
            terminate();
        }
    }

    public synchronized boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (!terminated) {
            long left = deadline - System.nanoTime();
            if (left <= 0) {
                return false;
            }
            wait(Math.max(1, (left + 999_999) / 1_000_000));
        }
        return true;
    }
}

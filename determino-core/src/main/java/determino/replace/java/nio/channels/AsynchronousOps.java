package determino.replace.java.nio.channels;

import java.nio.channels.CompletionHandler;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * What the sandbox's asynchronous channels share: an operation in progress, as the {@code Future} the program may
 * hold and the handler it may have given. Written as a program is (its monitors, waits and threads are the run's), as
 * the asynchronous channels are: they are inside whether or not {@code java.util.concurrent} is.
 */
final class AsynchronousOps {
    private AsynchronousOps() {}

    /** An operation's body: on a thread of its own, it waits for the network (or the disk) and does the I/O. */
    interface Io<V> {
        V run() throws Throwable;
    }

    /** What a cancel with {@code mayInterruptIfRunning} does: closes the channel, as the JDK's do. */
    interface Closer {
        void close() throws java.io.IOException;
    }

    /** An operation's result: its future, and the handler (or none) that hears of it once. */
    static final class Pending<V, A> implements Future<V> {
        private final A attachment;
        private final CompletionHandler<V, ? super A> handler;
        private final Closer closer;
        /** What a cancel does to its channel's later operations of the kind. */
        private final Runnable kill;
        /** 0 pending, 1 completed, 2 failed, 3 cancelled. */
        private int state;

        private V value;
        private Throwable failure;

        Pending(A attachment, CompletionHandler<V, ? super A> handler, Closer closer) {
            this(attachment, handler, closer, () -> {});
        }

        Pending(A attachment, CompletionHandler<V, ? super A> handler, Closer closer, Runnable kill) {
            this.attachment = attachment;
            this.handler = handler;
            this.closer = closer;
            this.kill = kill;
        }

        /** The operation's end: the future completes (unless cancelled), then the handler, if any, is told. */
        void finish(V v, Throwable t) {
            synchronized (this) {
                if (state == 0) {
                    state = t == null ? 1 : 2;
                    value = v;
                    failure = t;
                    notifyAll();
                }
            }
            if (handler != null) {
                if (t == null) {
                    handler.completed(v, attachment);
                } else {
                    handler.failed(t, attachment);
                }
            }
        }

        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            synchronized (this) {
                if (state != 0) {
                    return false;
                }
                state = 3;
                notifyAll();
            }
            kill.run();
            if (mayInterruptIfRunning && closer != null) {
                try {
                    closer.close();
                } catch (java.io.IOException e) {
                    // as the JDK: ignored
                }
            }
            return true;
        }

        @Override
        public synchronized boolean isCancelled() {
            return state == 3;
        }

        @Override
        public synchronized boolean isDone() {
            return state != 0;
        }

        @Override
        public synchronized V get() throws InterruptedException, ExecutionException {
            while (state == 0) {
                wait();
            }
            return report();
        }

        @Override
        public synchronized V get(long timeout, TimeUnit unit)
                throws InterruptedException, ExecutionException, TimeoutException {
            long deadline = System.nanoTime() + unit.toNanos(timeout);
            while (state == 0) {
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    throw new TimeoutException();
                }
                wait(Math.max(1, (left + 999_999) / 1_000_000));
            }
            return report();
        }

        private V report() throws ExecutionException {
            if (state == 3) {
                throw new java.util.concurrent.CancellationException();
            }
            if (state == 2) {
                throw new ExecutionException(failure);
            }
            return value;
        }
    }

    private static int ioThreads;

    /**
     * Runs {@code io} on a thread of its own (the JDK's poller and a pool thread in one), then {@code done}, which
     * ends the operation's pending state, then completes {@code p}: its handler is called there, on a thread of the
     * default group, or on one of {@code group}'s.
     */
    static <V, A> void start(AsynchronousChannelGroup group, Pending<V, A> p, Io<V> io, Runnable done) {
        Thread t = new Thread(
                () -> {
                    V v = null;
                    Throwable failure = null;
                    try {
                        v = io.run();
                    } catch (Throwable e) {
                        if (nz.rd.determino.internal.sandbox.Rt.over()) {
                            // The run ending, unwinding this thread: not the operation's failure.
                            if (e instanceof Error er) {
                                throw er;
                            }
                            throw e instanceof RuntimeException r ? r : new RuntimeException(e);
                        }
                        failure = e;
                    }
                    done.run();
                    V result = v;
                    Throwable thrown = failure;
                    group.complete(() -> p.finish(result, thrown));
                },
                "async-io-" + ioThreads++);
        t.setDaemon(true);
        t.start();
    }

    /** {@code timeout} in {@code unit} as a deadline on the run's clock, or 0 for none. */
    static long deadline(long timeout, TimeUnit unit) {
        return timeout <= 0 ? 0 : System.nanoTime() + unit.toNanos(timeout);
    }

    /** What a wait until {@code deadline} (0: none) may take, in milliseconds (0: for ever); a timeout once it has passed. */
    static long waitMillis(long deadline) throws java.nio.channels.InterruptedByTimeoutException {
        if (deadline == 0) {
            return 0;
        }
        long left = deadline - System.nanoTime();
        if (left <= 0) {
            throw new java.nio.channels.InterruptedByTimeoutException();
        }
        return Math.max(1, (left + 999_999) / 1_000_000);
    }
}

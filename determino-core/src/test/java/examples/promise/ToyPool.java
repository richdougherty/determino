package examples.promise;

import java.util.ArrayDeque;

/** A fixed pool of daemon worker threads sharing one queue, built on wait/notify. */
public final class ToyPool implements ExecutionContext {
    private final ArrayDeque<Runnable> queue = new ArrayDeque<>();

    public ToyPool(int threads) {
        this(threads, "worker");
    }

    public ToyPool(int threads, String name) {
        for (int i = 0; i < threads; i++) {
            Thread t = new Thread(this::work, name + "-" + i);
            t.setDaemon(true);
            t.start();
        }
    }

    @Override
    public void execute(Runnable task) {
        synchronized (this) {
            queue.add(task);
            notify();
        }
    }

    private void work() {
        while (true) {
            Runnable task;
            synchronized (this) {
                if (Bug.is(Bug.POOL_IF)) {
                    if (queue.isEmpty()) {
                        waitHere();
                    }
                } else {
                    while (queue.isEmpty()) {
                        waitHere();
                    }
                }
                task = queue.poll();
            }
            try {
                task.run();
            } catch (Throwable e) {
                // Scala's ExecutionContext.reportFailure.
                System.err.println("worker failed: " + e);
            }
        }
    }

    private void waitHere() {
        try {
            wait();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }
}

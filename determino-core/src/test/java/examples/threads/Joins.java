package examples.threads;

import java.time.Duration;

/** Waits for another thread's end, as {@code Thread}'s own code makes them: by its monitor. */
public final class Joins {
    private Joins() {}

    /** Told to stop, and joined, under the monitor that it takes itself to ask whether to. */
    static final class Worker extends Thread {
        private boolean stop;

        @Override
        public void run() {
            while (!stopped()) {
                Thread.yield();
            }
        }

        private synchronized boolean stopped() {
            return stop;
        }

        synchronized void end(boolean timed) throws InterruptedException {
            stop = true;
            if (timed) {
                join(60_000);
            } else {
                join();
            }
        }
    }

    public static String underItsMonitor(boolean timed) throws InterruptedException {
        Worker worker = new Worker();
        worker.start();
        worker.end(timed);
        return "alive " + worker.isAlive();
    }

    /** Its worker doesn't stop. */
    public static String underItsMonitorInVain() throws InterruptedException {
        Thread worker = new Thread(() -> {
            synchronized (Joins.class) {
                Thread.yield();
            }
        });
        synchronized (Joins.class) {
            worker.start();
            synchronized (worker) {
                worker.join(100);
                return "alive " + worker.isAlive() + ", held " + Thread.holdsLock(worker);
            }
        }
    }

    /** {@code join()} written out. */
    public static String wait(boolean asksFirst) throws InterruptedException {
        Thread worker = new Thread(() -> {});
        worker.start();
        synchronized (worker) {
            while (!asksFirst || worker.isAlive()) {
                worker.wait();
                asksFirst = true;
            }
        }
        return "ended";
    }

    /** Joins a thread that has ended, being interrupted. */
    public static String interrupted(boolean virtual) throws InterruptedException {
        Thread ended = virtual ? Thread.ofVirtual().start(() -> {}) : Thread.ofPlatform().start(() -> {});
        ended.join();
        Thread.currentThread().interrupt();
        ended.join();
        ended.join(1_000);
        ended.join(Duration.ofSeconds(1));
        return "joined, interrupted " + Thread.interrupted();
    }

    /** Joins one that hasn't. */
    public static String interruptedInVain() {
        Thread worker = new Thread(() -> {
            synchronized (Joins.class) {
                Thread.yield();
            }
        });
        synchronized (Joins.class) {
            worker.start();
            Thread.currentThread().interrupt();
            try {
                worker.join();
                return "joined";
            } catch (InterruptedException e) {
                return "refused, interrupted " + Thread.interrupted();
            }
        }
    }
}

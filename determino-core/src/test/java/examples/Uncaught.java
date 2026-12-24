package examples;

public class Uncaught {
    public static void main(String[] args) throws InterruptedException {
        Thread t = new Thread(() -> {
            throw new IllegalStateException("boom");
        });
        t.start();
        t.join();
        System.out.println("main carries on");
    }

    /** A thread's own handler, then the default, then neither (the group prints). */
    public static String handlers() throws InterruptedException {
        StringBuilder seen = new StringBuilder();
        Thread a = new Thread(() -> {
            throw new IllegalStateException("boom-a");
        }, "a");
        a.setUncaughtExceptionHandler((t, e) -> seen.append("own: ").append(t.getName()).append(' ').append(e.getMessage()));
        a.start();
        a.join();
        Thread.UncaughtExceptionHandler d = (t, e) -> seen.append("; default: ").append(t.getName()).append(' ').append(e.getMessage());
        Thread.setDefaultUncaughtExceptionHandler(d);
        Thread b = new Thread(() -> {
            throw new IllegalStateException("boom-b");
        }, "b");
        b.start();
        b.join();
        boolean kept = Thread.getDefaultUncaughtExceptionHandler() == d;
        Thread.setDefaultUncaughtExceptionHandler(null);
        Thread c = new Thread(() -> {
            throw new IllegalStateException("boom-c");
        }, "c");
        boolean groupHandler = c.getUncaughtExceptionHandler() != null;
        c.start();
        c.join();
        return seen + "; after reset, group prints: " + groupHandler + "; default handler kept: " + kept;
    }

    /** A handler that throws: the JVM ignores what it throws, and the thread ends as usual. */
    public static String throwingHandler() throws InterruptedException {
        Thread a = new Thread(() -> {
            throw new IllegalStateException("boom");
        }, "a");
        a.setUncaughtExceptionHandler((t, e) -> {
            throw new IllegalArgumentException("the handler's own");
        });
        a.start();
        a.join();
        return "joined, alive " + a.isAlive() + ", " + a.getState();
    }

    /** A handler a Thread subclass sets with {@code super.setUncaughtExceptionHandler}, as ForkJoinWorkerThread does. */
    public static void superHandler() throws InterruptedException {
        StringBuilder seen = new StringBuilder();
        class Own extends Thread {
            Own() {
                super("own");
                super.setUncaughtExceptionHandler((t, e) -> seen.append("own: ").append(t.getName()).append(' ').append(e.getMessage()));
            }

            @Override
            public void run() {
                throw new IllegalStateException("boom");
            }
        }
        Own t = new Own();
        boolean set = t.getUncaughtExceptionHandler() != null && t.getUncaughtExceptionHandler() != t.getThreadGroup();
        t.start();
        t.join();
        System.out.println(seen + "; handler set: " + set);
    }

    /** A ForkJoinPool's handler, for a worker that fails as it starts (the JSR-166 TCK's testSetUncaughtExceptionHandler). */
    public static void poolHandler() throws InterruptedException {
        java.util.concurrent.CountDownLatch seen = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger made = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.ForkJoinPool p = new java.util.concurrent.ForkJoinPool(1,
                pool -> made.incrementAndGet() > 1 ? null : new java.util.concurrent.ForkJoinWorkerThread(pool) {
                    @Override
                    protected void onStart() {
                        super.onStart();
                        throw new IllegalStateException("boom");
                    }
                }, (t, e) -> seen.countDown(), false);
        p.execute(() -> { });
        boolean taken = seen.await(10, java.util.concurrent.TimeUnit.SECONDS);
        p.shutdownNow();
        System.out.println("handler took it: " + taken);
    }
}

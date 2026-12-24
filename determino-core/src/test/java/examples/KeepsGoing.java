package examples;

/** Threads that catch everything and go on, as many a worker loop does ({@code EndOfRunTest}). */
public final class KeepsGoing {
    private KeepsGoing() {}

    private static int turns;

    private static void start(Runnable loop) {
        new Thread(loop).start();
    }

    public static void sleeping() {
        start(() -> {
            while (true) {
                try {
                    Thread.sleep(1_000);
                } catch (Throwable e) {
                    turns++;
                }
            }
        });
    }

    public static void locking() {
        Object lock = new Object();
        start(() -> {
            while (true) {
                try {
                    synchronized (lock) {
                        synchronized (KeepsGoing.class) {
                            turns++;
                        }
                    }
                } catch (Throwable e) {
                    // Whatever it was.
                }
            }
        });
    }

    public static void finishing() {
        start(() -> {
            while (true) {
                try {
                    try {
                        Thread.sleep(1_000);
                    } finally {
                        turns++;
                        Thread.yield();
                    }
                } catch (Error | RuntimeException | InterruptedException e) {
                    turns--;
                }
            }
        });
    }

    public static void leavingByFinally() {
        start(() -> {
            while (true) {
                try {
                    Thread.sleep(1_000);
                } finally {
                    continue;
                }
            }
        });
    }

    public static void unlocking() {
        java.util.concurrent.locks.ReentrantLock lock = new java.util.concurrent.locks.ReentrantLock();
        start(() -> {
            while (true) {
                try {
                    lock.lock();
                    try {
                        Thread.sleep(1_000);
                    } finally {
                        lock.unlock();
                    }
                } catch (Throwable e) {
                    // Whatever it was.
                }
            }
        });
    }

    /** A {@code PrintStream} of the program's own: the JDK's code locks it by its monitor, on every JDK. */
    private static final class Own extends java.io.PrintStream {
        Own() {
            super(java.io.OutputStream.nullOutputStream());
        }
    }

    /** Two threads in the JDK's own {@code synchronized} blocks. */
    public static void printing() {
        Own out = new Own();
        for (int i = 0; i < 2; i++) {
            start(() -> {
                while (true) {
                    out.print('x');
                }
            });
        }
    }

    private static java.io.Writer logged;

    /** Daemons that write as a logger does, cut off by the program's end. JDK 25's writers lock by monitor, JDK 21's by an internal lock. */
    public static void logging() throws Exception {
        logged = new java.io.OutputStreamWriter(new java.io.ByteArrayOutputStream());
        for (int i = 0; i < 2; i++) {
            Thread t = new Thread(() -> {
                try {
                    logged.write("a message");
                    logged.flush();
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
            t.setDaemon(true);
            t.start();
        }
        logged.write("the end");
    }
}

import java.lang.ref.Cleaner;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.concurrent.locks.LockSupport;

/** Writes a plain field and has another thread read it afterwards, by each way in which the language puts the one before the other. */
public class HandsOver {
    static int value, seen;
    static volatile boolean waits;

    static class Kept {
        int inside;
        final int[] with;

        Kept(int[] with) {
            inside = 7;
            this.with = with;
        }

        @Override
        @SuppressWarnings({"removal", "deprecation"})
        protected void finalize() {
            seen = inside + with[0];
            done();
        }
    }

    static boolean isDone;

    static synchronized void done() {
        isDone = true;
        HandsOver.class.notifyAll();
    }

    static synchronized void awaits() throws InterruptedException {
        while (!isDone) HandsOver.class.wait();
    }

    static void finalizes() {
        int[] with = {5};
        new Kept(with);
    }

    static void cleans(Cleaner cleaner) {
        int[] with = {6};
        cleaner.register(new Object(), () -> {
            seen = with[0];
            done();
        });
        with[0] = 8;
    }

    static WeakReference<Object> queued(ReferenceQueue<Object> queue) {
        Object o = new Object();
        WeakReference<Object> weak = new WeakReference<>(o, queue);
        value = 9;
        Reference.reachabilityFence(o);
        return weak;
    }

    public static void main(String[] args) throws Exception {
        switch (args[0]) {
            case "join", "alive" -> {
                Thread t = new Thread(() -> value = 1);
                t.start();
                if (args[0].equals("join")) t.join();
                while (t.isAlive()) Thread.onSpinWait();
                seen = value;
            }
            case "sleep", "wait", "park", "asks", "joins" -> {
                Object o = new Object();
                Thread main = Thread.currentThread();
                Thread t = new Thread(() -> {
                    try {
                        switch (args[0]) {
                            case "sleep" -> Thread.sleep(1000);
                            case "wait" -> {
                                synchronized (o) {
                                    o.wait();
                                }
                            }
                            case "joins" -> main.join();
                            case "park" -> {
                                while (!Thread.interrupted()) LockSupport.park();
                            }
                            default -> {
                                while (!Thread.currentThread().isInterrupted()) Thread.onSpinWait();
                            }
                        }
                    } catch (InterruptedException e) {
                        // That is how it knows.
                    }
                    seen = value;
                    done();
                });
                t.start();
                value = 2;
                t.interrupt();
                awaits();
            }
            case "none" -> {
                Thread t = new Thread(() -> seen = value);
                t.start();
                value = 3;
                t.join();
            }
            case "finalizer" -> {
                finalizes();
                System.gc();
                awaits();
            }
            case "cleaner" -> {
                cleans(Cleaner.create());
                System.gc();
                awaits();
            }
            case "queue" -> {
                ReferenceQueue<Object> queue = new ReferenceQueue<>();
                Thread t = new Thread(() -> {
                    try {
                        queue.remove();
                        seen = value;
                    } catch (InterruptedException e) {
                        throw new AssertionError(e);
                    }
                });
                t.start();
                WeakReference<Object> weak = queued(queue);
                System.gc();
                t.join();
                Reference.reachabilityFence(weak);
            }
            default -> throw new IllegalArgumentException(args[0]);
        }
        System.out.println(args[0] + " " + seen);
    }
}

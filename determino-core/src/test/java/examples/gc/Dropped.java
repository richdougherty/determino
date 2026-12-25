package examples.gc;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicReference;

/** An object used in one of several ways and then dropped: a JVM's System.gc() clears the weak reference to it. */
public class Dropped {
    static class Payload {
        Payload other;
        int number = 1;
    }

    static class Holder {
        final AtomicReference<Payload> atomic = new AtomicReference<>(new Payload());
        Payload field = new Payload();

        Payload get() {
            return field;
        }
    }

    private static int sum;
    private static Payload shared;
    private static volatile int fence;

    private static WeakReference<Payload> use(String how) {
        Payload p = new Payload();
        switch (how) {
            case "read" -> sum += p.number;
            case "self" -> {
                p.other = p;
                sum += p.other.number;
            }
            case "pair" -> {
                Payload q = new Payload();
                p.other = q;
                q.other = p;
                sum += p.other.other.number;
            }
            case "getter" -> {
                Holder h = new Holder();
                p = h.get();
                sum += h.get().number;
            }
            case "atomic" -> {
                Holder h = new Holder();
                p = h.atomic.get();
                sum += h.atomic.getPlain().number;
            }
            case "element" -> {
                Payload[] a = {p};
                sum += a[0].number + a[0].number;
            }
            case "static" -> {
                shared = p;
                sum += shared.number;
                shared = null;
            }
            case "beforeAVolatileStore" -> {
                p.other = p;
                sum += p.other.number;
                fence = 1;
            }
            case "locked" -> {
                synchronized (p) {
                    sum += p.number;
                }
            }
            default -> throw new IllegalArgumentException(how);
        }
        return new WeakReference<>(p);
    }

    public static String byItsOwnThread(String how) {
        WeakReference<Payload> w = use(how);
        System.gc();
        return w.get() == null ? "cleared" : "kept";
    }

    /** The thread that used it is still running when another collects. */
    public static String byAnotherThread(String how) throws Exception {
        Object lock = new Object();
        WeakReference<?>[] w = new WeakReference<?>[1];
        boolean[] done = new boolean[1];
        Thread t = new Thread(() -> {
            WeakReference<Payload> of = use(how);
            synchronized (lock) {
                w[0] = of;
                lock.notifyAll();
                while (!done[0]) {
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        });
        t.start();
        String saw;
        synchronized (lock) {
            while (w[0] == null) {
                lock.wait();
            }
            System.gc();
            saw = w[0].get() == null ? "cleared" : "kept";
            done[0] = true;
            lock.notifyAll();
        }
        t.join();
        return saw;
    }

    private static boolean stop;

    /** A loop that a compiler has hoisted the read of {@code stop} out of doesn't see it after a collection either. */
    public static String aHoistedLoop() throws Exception {
        Thread t = new Thread(() -> {
            while (!stop) {}
        }, "spinner");
        t.start();
        stop = true;
        System.gc();
        fence = 1;
        t.join();
        return "ended";
    }

    /** Two threads and many objects, some of them dropped and found by a stale read or not. */
    public static String churn() throws Exception {
        StringBuilder seen = new StringBuilder();
        Holder h = new Holder();
        Thread t = new Thread(() -> {
            for (int i = 0; i < 20; i++) {
                Payload p = new Payload();
                p.number = i;
                p.other = h.field;
                h.field = p;
                h.atomic.setPlain(p);
            }
        });
        t.start();
        for (int i = 0; i < 20; i++) {
            Payload p = h.field, q = h.atomic.getPlain();
            seen.append(p.number).append(p.other == null ? "-" : "+").append(q.number).append(' ');
            sum = i; // A write, so that a search takes no two rounds for the same step repeated (Spins).
            if (i == 10) {
                System.gc();
            }
        }
        t.join();
        return seen.toString();
    }
}

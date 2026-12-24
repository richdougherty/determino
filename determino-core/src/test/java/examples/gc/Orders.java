package examples.gc;

import java.lang.ref.Cleaner;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * One thread uses an object and drops it; what runs once the object is dead reads what that thread did. The memory
 * consistency properties of {@code java.lang.ref} say when that is no race, and JLS 12.6 for a finalizer.
 */
public final class Orders {
    private Orders() {}

    private static Object made() {
        return new Object();
    }

    /** Uses the object in {@code held}, which it takes out, and is done with it: with a fence after what it did, or none. */
    private static Thread user(Object[] held, List<String> did, boolean fence) {
        Thread t = new Thread(() -> {
            Object o = held[0];
            held[0] = null;
            did.add("used " + (o != null));
            if (fence) {
                Reference.reachabilityFence(o);
            }
            o = null;
        });
        t.start();
        return t;
    }

    /** Whoever finds the reference on its queue reads what the object's user did. */
    public static String queued(boolean fence) {
        Object[] held = {made()};
        List<String> did = new ArrayList<>();
        ReferenceQueue<Object> queue = new ReferenceQueue<>();
        Reference<Object> r = new WeakReference<>(held[0], queue);
        user(held, did, fence);
        for (int i = 0; i < 2; i++) {
            System.gc();
            Thread.yield();
            if (queue.poll() == r) {
                return "" + did;
            }
        }
        return "not yet";
    }

    /** The same by a cleaning action. */
    public static String cleaned(boolean fence) throws InterruptedException {
        Object[] held = {made()};
        List<String> did = new ArrayList<>();
        String[] read = new String[1];
        CountDownLatch cleaned = new CountDownLatch(1);
        Cleaner.create().register(held[0], () -> {
            read[0] = "" + did;
            cleaned.countDown();
        });
        user(held, did, fence);
        System.gc();
        return cleaned.await(1, TimeUnit.MILLISECONDS) ? read[0] : "not yet";
    }

    /** A thread registers a cleaning action for an object that nobody holds. */
    public static String registered() throws InterruptedException {
        int[] made = {0}, read = {-1};
        CountDownLatch cleaned = new CountDownLatch(1);
        Cleaner cleaner = Cleaner.create();
        new Thread(() -> {
                    made[0] = 1;
                    cleaner.register(made(), () -> {
                        read[0] = made[0];
                        cleaned.countDown();
                    });
                })
                .start();
        for (int i = 0; i < 2; i++) {
            System.gc();
            if (cleaned.await(1, TimeUnit.MILLISECONDS)) {
                return "" + read[0];
            }
        }
        return "not yet";
    }

    @SuppressWarnings("removal")
    static class Finalized {
        static CountDownLatch done;
        static String read;

        List<String> parts = new ArrayList<>();

        Finalized() {
            parts.add("made");
        }

        @Override
        protected void finalize() {
            read = "" + parts;
            done.countDown();
        }
    }

    /** Its finalizer is its super class's. */
    static final class More extends Finalized {
        More() {
            parts.add("whole");
        }
    }

    private static void makeOne() {
        new More();
    }

    /** A finalizer reads what the constructor made, on another thread than the one that ran it. */
    public static String finalized() throws InterruptedException {
        Finalized.done = new CountDownLatch(1);
        new Thread(Orders::makeOne).start();
        for (int i = 0; i < 2; i++) {
            System.gc();
            if (Finalized.done.await(1, TimeUnit.MILLISECONDS)) {
                return Finalized.read;
            }
        }
        return "not yet";
    }
}

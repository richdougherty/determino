package examples.atomic;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;

/** getAndUpdate / updateAndGet / getAndAccumulate / accumulateAndGet: the JDK's loop, a step at a time. */
public final class Functional {
    private Functional() {}

    volatile String field = "";
    static final AtomicReferenceFieldUpdater<Functional, String> FIELD =
            AtomicReferenceFieldUpdater.newUpdater(Functional.class, String.class, "field");

    /** Three threads, every functional form: nothing lost, and each function call is counted. */
    public static String counters() throws InterruptedException {
        AtomicInteger i = new AtomicInteger();
        AtomicLong l = new AtomicLong();
        AtomicReference<List<Integer>> r = new AtomicReference<>(List.of());
        AtomicIntegerArray a = new AtomicIntegerArray(2);
        Functional f = new Functional();
        AtomicInteger calls = new AtomicInteger();
        List<Thread> ts = new ArrayList<>();
        for (int t = 0; t < 3; t++) {
            int id = t;
            Thread th = new Thread(() -> {
                for (int k = 0; k < 2; k++) {
                    i.updateAndGet(v -> { calls.incrementAndGet(); return v + 1; });
                    l.getAndAccumulate(10, Long::sum);
                    r.getAndUpdate(v -> { List<Integer> n = new ArrayList<>(v); n.add(id); return List.copyOf(n); });
                    a.accumulateAndGet(1, 2, Integer::sum);
                    FIELD.getAndUpdate(f, v -> v + id);
                }
            });
            ts.add(th);
            th.start();
        }
        for (Thread th : ts) {
            th.join();
        }
        return i.get() + " " + l.get() + " " + r.get().size() + " " + a + " " + f.field.length() + " " + (calls.get() >= 6);
    }

    static volatile String published;

    /**
     * The function's last write (publishing what it built) can be seen by another thread before the CAS installs the
     * value: the CAS is a step of its own.
     */
    public static String sideEffectBeforeCas() throws InterruptedException {
        AtomicReference<String> ref = new AtomicReference<>("old");
        String[] seen = new String[1];
        Thread a = new Thread(() -> ref.getAndUpdate(v -> {
            published = "new";
            return "new";
        }), "A");
        Thread b = new Thread(() -> {
            while (published == null) {
                Thread.yield();
            }
            seen[0] = ref.get();
        }, "B");
        a.start();
        b.start();
        a.join();
        b.join();
        return seen[0];
    }
}

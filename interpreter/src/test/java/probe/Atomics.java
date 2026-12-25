package probe;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;

/** The atomic classes, alone and from two threads. */
public class Atomics {
    volatile int count;
    volatile String name = "a";
    static final AtomicIntegerFieldUpdater<Atomics> COUNT = AtomicIntegerFieldUpdater.newUpdater(Atomics.class, "count");
    static final AtomicReferenceFieldUpdater<Atomics, String> NAME = AtomicReferenceFieldUpdater.newUpdater(Atomics.class, String.class, "name");

    public static Object run() throws InterruptedException {
        StringBuilder out = new StringBuilder();
        AtomicInteger i = new AtomicInteger(5);
        out.append(i.incrementAndGet()).append(i.getAndAdd(10)).append(i.compareAndSet(16, 1)).append(i.compareAndSet(16, 2)).append(i.get()).append(' ');
        AtomicLong l = new AtomicLong(1L << 40);
        out.append(l.addAndGet(3)).append(l.updateAndGet(x -> x * 2)).append(' ');
        AtomicReference<String> r = new AtomicReference<>("x");
        out.append(r.getAndSet("y")).append(r.compareAndSet("y", "z")).append(r.compareAndExchange("q", "w")).append(r.get()).append(' ');
        AtomicIntegerArray a = new AtomicIntegerArray(4);
        a.set(2, 7);
        out.append(a.incrementAndGet(2)).append(a.getAndSet(3, 9)).append(a.get(3)).append(a.length()).append(' ');
        Atomics o = new Atomics();
        out.append(COUNT.incrementAndGet(o)).append(COUNT.compareAndSet(o, 1, 4)).append(o.count).append(NAME.getAndSet(o, "b")).append(NAME.compareAndSet(o, "b", "c")).append(o.name).append(' ');
        AtomicInteger shared = new AtomicInteger();
        AtomicLong sharedLong = new AtomicLong();
        AtomicReference<Integer> sharedRef = new AtomicReference<>(0);
        Runnable work = () -> {
            for (int k = 0; k < 20; k++) {
                shared.incrementAndGet();
                sharedLong.addAndGet(2);
                COUNT.incrementAndGet(o);
                while (true) {
                    Integer old = sharedRef.get();
                    if (sharedRef.compareAndSet(old, old + 1)) {
                        break;
                    }
                }
            }
        };
        Thread t1 = new Thread(work);
        Thread t2 = new Thread(work);
        t1.start();
        t2.start();
        t1.join();
        t2.join();
        out.append(shared.get()).append(' ').append(sharedLong.get()).append(' ').append(o.count).append(' ').append(sharedRef.get());
        return out.toString();
    }
}

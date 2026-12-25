package probe;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Two threads each add one by a compare-and-set loop on an AtomicReference, and one by AtomicInteger: nothing may be lost. */
public class CasCounter {
    public static Object run() throws InterruptedException {
        AtomicReference<Integer> ref = new AtomicReference<>(0);
        AtomicInteger n = new AtomicInteger();
        Runnable add = () -> {
            Integer old;
            do {
                old = ref.get();
            } while (!ref.compareAndSet(old, old + 1));
            n.incrementAndGet();
        };
        Thread a = new Thread(add), b = new Thread(add);
        a.start();
        b.start();
        a.join();
        b.join();
        return ref.get() + "," + n.get();
    }
}

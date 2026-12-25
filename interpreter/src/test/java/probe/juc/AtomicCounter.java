package probe.juc;

import java.util.concurrent.atomic.AtomicInteger;

/** Two threads incrementAndGet one AtomicInteger: they are told 1 and 2 in some order, and it holds 2. */
public class AtomicCounter {
    public static Object run() throws Exception {
        AtomicInteger n = new AtomicInteger();
        int[] told = new int[2];
        Thread a = new Thread(() -> told[0] = n.incrementAndGet());
        Thread b = new Thread(() -> told[1] = n.incrementAndGet());
        a.start();
        b.start();
        a.join();
        b.join();
        return told[0] + "," + told[1] + " holds " + n.get();
    }
}

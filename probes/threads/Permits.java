// flags: ; seconds: 180
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.locks.LockSupport;

/** Does park return at once with nobody to unpark it, after a sleep or a cleared interrupt? In what order do notifyAll's waiters return? */
public class Permits {
    public static void main(String[] args) throws Exception {
        for (Thread.Builder kind : List.of(Thread.ofPlatform(), Thread.ofVirtual())) {
            System.out.println(kind.unstarted(() -> {}).isVirtual() ? "virtual thread" : "platform thread");
            kind.start(() -> {
                try {
                    Thread.sleep(5);
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                System.out.println("  after a sleep: park took " + parkMs() + " ms, the next " + parkMs() + " ms");
            }).join();
            kind.start(() -> {
                Thread.currentThread().interrupt();
                Thread.interrupted();
                System.out.println("  after an interrupt, cleared: park took " + parkMs() + " ms, the next " + parkMs() + " ms");
            }).join();
            Thread early = kind.unstarted(() -> System.out.println("  unparked before it was started: park took " + parkMs() + " ms"));
            LockSupport.unpark(early);
            early.start();
            early.join();
        }
        Map<String, Integer> orders = new TreeMap<>();
        for (int i = 0; i < 200; i++) {
            orders.merge(orderAfterNotifyAll(4), 1, Integer::sum);
        }
        System.out.println("4 threads wait, 0 the longest; the order in which they return after notifyAll, 200 times: " + orders);
    }

    /** At most 300 ms: that long means that nothing ended it. */
    private static long parkMs() {
        long start = System.nanoTime();
        LockSupport.parkNanos(300_000_000L);
        return (System.nanoTime() - start) / 1_000_000;
    }

    private static String orderAfterNotifyAll(int n) throws InterruptedException {
        Object lock = new Object();
        List<Integer> order = Collections.synchronizedList(new ArrayList<>());
        Thread[] waiting = new Thread[n];
        for (int i = 0; i < n; i++) {
            int id = i;
            waiting[i] = new Thread(() -> {
                synchronized (lock) {
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        throw new AssertionError(e);
                    }
                    order.add(id);
                }
            });
            waiting[i].start();
            while (waiting[i].getState() != Thread.State.WAITING) {
                Thread.sleep(1);
            }
        }
        synchronized (lock) {
            lock.notifyAll();
            Thread.sleep(20);
        }
        for (Thread t : waiting) {
            t.join();
        }
        return order.toString();
    }
}

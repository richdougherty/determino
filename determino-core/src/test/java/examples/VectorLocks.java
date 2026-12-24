package examples;

import java.util.List;
import java.util.Vector;

/** Vector's own synchronized methods, interacting with guest code that locks the same Vector. */
public class VectorLocks {
    /** Holding a Vector's monitor must keep other threads' add() calls out. */
    public static String excludes() throws InterruptedException {
        Vector<Integer> v = new Vector<>();
        Thread a = new Thread(() -> {
            synchronized (v) {
                v.add(1);
                sleep(10);
                v.add(2);
            }
        });
        Thread b = new Thread(() -> v.add(3));
        a.start();
        b.start();
        a.join();
        b.join();
        return v.toString();
    }

    /** Lock ordering between a guest lock and Vector's internal monitor: a real deadlock. */
    public static String deadlock() throws InterruptedException {
        Vector<Integer> v = new Vector<>();
        Object lock = new Object();
        Thread a = new Thread(() -> {
            synchronized (v) {
                sleep(10);
                synchronized (lock) {
                    v.add(1);
                }
            }
        }, "a");
        Thread b = new Thread(() -> {
            synchronized (lock) {
                sleep(10);
                v.add(2); // Vector.add is synchronized: blocks on v's monitor, held by a.
            }
        }, "b");
        a.start();
        b.start();
        a.join();
        b.join();
        return v.toString();
    }

    /** Vector is thread safe: concurrent adds never lose elements, however they interleave. */
    public static int concurrentAdds() throws InterruptedException {
        List<Integer> v = new Vector<>();
        Runnable adder = () -> {
            for (int i = 0; i < 20; i++) {
                v.add(i);
            }
        };
        Thread a = new Thread(adder);
        Thread b = new Thread(adder);
        a.start();
        b.start();
        a.join();
        b.join();
        return v.size();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }
}

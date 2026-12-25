package probe.mark;

import java.util.concurrent.CountDownLatch;
import nz.rd.determino.guest.Search;

/**
 * An object published without care, inside a program that does much else first: a map is filled, two threads are
 * started and wait at a latch. Only the stretch from the latch's release to the reader's read is searched.
 */
public class Publish {
    static final class Box {
        int f;
    }

    static Box box;
    static int seen = -1;

    public static Object run() throws Exception {
        java.util.Map<String, Integer> setUp = new java.util.concurrent.ConcurrentHashMap<>();
        for (int i = 0; i < 50; i++) {
            setUp.merge("k" + (i % 7), i, Integer::sum);
        }
        CountDownLatch go = new CountDownLatch(1);
        Thread a = new Thread(() -> {
            await(go);
            Box b = new Box();
            b.f = 1;
            box = b;
        });
        Thread c = new Thread(() -> {
            await(go);
            Box r = box;
            if (r != null) {
                seen = r.f;
            }
        });
        a.start();
        c.start();
        Search.from();
        go.countDown();
        a.join();
        c.join();
        Search.until();
        return seen + " " + setUp.get("k3");
    }

    private static void await(CountDownLatch l) {
        try {
            l.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}

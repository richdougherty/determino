package examples;

/** T blocks on a lock main holds across a timed wait; from then on only one thread at a time can run (w8-commons-io-pool). */
public class BlockedOnHeldLock {
    static final Object L = new Object();
    static volatile int v;

    static void before() {
        v++;
    }

    static void inside() {
        v++;
    }

    static void mark() {
        v++;
    }

    public static String run(String mode) throws Exception {
        Thread t = new Thread(() -> {
            before();
            synchronized (L) {
                v++;
            }
        }, "T");
        t.start();
        Thread.sleep(10);
        synchronized (L) {
            inside();
            if (mode.equals("sleep")) {
                Thread.sleep(1000);
            } else {
                L.wait(1000);
            }
        }
        mark();
        t.join();
        return "ok";
    }
}

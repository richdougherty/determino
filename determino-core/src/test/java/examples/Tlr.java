package examples;

import java.util.concurrent.ThreadLocalRandom;

/** {@code ThreadLocalRandom}: per-thread, and deterministic for a given seed. */
public final class Tlr {
    private Tlr() {}

    public static String draws() throws InterruptedException {
        StringBuilder sb = new StringBuilder();
        Thread t = new Thread(() -> {
            synchronized (sb) {
                sb.append(ThreadLocalRandom.current().nextInt(1000)).append(' ');
            }
        }, "t");
        t.start();
        int mine = ThreadLocalRandom.current().nextInt(1000);
        t.join();
        return sb.append(mine).toString();
    }
}

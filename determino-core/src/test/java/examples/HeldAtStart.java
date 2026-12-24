package examples;

/**
 * P arrives at {@code site} (about to write 2) while R, the next step's thread, sleeps: P is the only runnable thread.
 * A script that starts at P's arrival must hold P there, so R reads 1.
 */
public class HeldAtStart {
    static volatile int state;

    static void site() {
        state = 2;
    }

    static void rDone() {
        state += 0;
    }

    public static String run() throws InterruptedException {
        state = 0;
        int[] seen = new int[1];
        Thread r = new Thread(() -> {
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                return;
            }
            seen[0] = state;
            rDone();
        }, "R");
        Thread p = new Thread(() -> {
            state = 1;
            site();
            state = 3;
        }, "P");
        r.start();
        p.start();
        r.join();
        p.join();
        return "R saw " + seen[0];
    }
}

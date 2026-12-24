package examples;

/**
 * A timeout that runs out while another thread is busy: T1 sleeps 10 ms and then sets {@code done}; T2 does some
 * work (plain stores) and then reads {@code done}. {@code "seen"} needs time to pass while T2 could still run
 * ({@code busyTime}); otherwise T2's work, which takes no time, always finishes first: {@code "not seen"}.
 */
public class TimeoutDuringWork {
    static volatile boolean done;
    static int z;

    public static String run(int work) throws InterruptedException {
        boolean[] seen = new boolean[1];
        Thread a = new Thread(() -> {
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                return;
            }
            done = true;
        }, "T1");
        Thread b = new Thread(() -> {
            for (int i = 0; i < work; i++) {
                z = i;
            }
            seen[0] = done;
        }, "T2");
        a.start();
        b.start();
        a.join();
        b.join();
        return seen[0] ? "seen" : "not seen";
    }
}

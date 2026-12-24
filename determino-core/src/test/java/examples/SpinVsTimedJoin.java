package examples;

/** R spins (onSpinWait or yield) for a flag nobody sets; main gives up after a timed join, as a watchdog would. */
public class SpinVsTimedJoin {
    static volatile boolean flag;

    public static String run(String how, long joinMillis) throws InterruptedException {
        flag = false;
        Thread r = new Thread(() -> {
            while (!flag) {
                if (how.equals("yield")) {
                    Thread.yield();
                } else if (how.equals("spinWait")) {
                    Thread.onSpinWait();
                }
            }
        }, "R");
        r.setDaemon(true);
        r.start();
        r.join(joinMillis);
        return r.isAlive() ? "R still spinning after " + joinMillis + " ms" : "R ended";
    }
}

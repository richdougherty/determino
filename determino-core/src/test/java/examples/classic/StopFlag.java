package examples.classic;

/**
 * A worker loops until asked to stop. With a plain flag, a JIT may read it once and keep the
 * value in a register: the worker never stops (Effective Java, item 78). Only shows with
 * {@code compilerReorderings}: the interpreter would see the flag change.
 */
public final class StopFlag {
    public enum Bug {
        NONE,
        /** The flag isn't volatile. */
        PLAIN_FLAG
    }

    private boolean plainStop;
    private volatile boolean stop;

    public static String scenario(String bug) throws InterruptedException {
        Bug b = Bug.valueOf(bug);
        StopFlag f = new StopFlag();
        Thread worker = new Thread(() -> {
            long spins = 0;
            while (b == Bug.PLAIN_FLAG ? !f.plainStop : !f.stop) {
                spins++;
            }
        }, "worker");
        worker.start();
        // (Not a sleep: virtual time only passes when every thread is blocked, and the worker never is.)
        Thread.yield();
        if (b == Bug.PLAIN_FLAG) {
            f.plainStop = true;
        } else {
            f.stop = true;
        }
        worker.join();
        return "stopped";
    }
}

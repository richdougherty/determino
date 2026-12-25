package examples.spin;

/** Loops that wait for another thread a limited number of times: what {@code Spins} may sample. */
public final class Retries {
    private static volatile boolean ready;

    private Retries() {}

    /** Gives up after 37 tries: "ready" if the other thread got in first, else "gave up". */
    public static String giveUp() throws InterruptedException {
        Thread p = setter();
        int tries = 0;
        while (!ready && tries < 37) {
            tries++;
        }
        String result = ready ? "ready" : "gave up";
        p.join();
        return result;
    }

    /** Says how many tries it took when that is exactly 30: an outcome of one count only. */
    public static String exactCount() throws InterruptedException {
        Thread p = setter();
        int tries = 0;
        while (!ready && tries < 100) {
            tries++;
        }
        p.join();
        return tries == 30 ? "thirty" : "other";
    }

    /** A thread spins until a flag is set, by one that sleeps first; whether it sees what is written after the flag. */
    public static String stopFlag(long nanos) throws InterruptedException {
        ready = false;
        after = 0;
        int[] saw = new int[1];
        Thread spinner = new Thread(() -> {
            while (!ready) {}
            saw[0] = after;
        });
        spinner.start();
        java.util.concurrent.locks.LockSupport.parkNanos(nanos);
        ready = true;
        after = 1;
        spinner.join();
        return "after=" + saw[0];
    }

    private static volatile int after;

    private static Thread setter() {
        ready = false;
        Thread p = new Thread(() -> ready = true);
        p.start();
        return p;
    }

    private static int first;
    private static int second;

    /** A thread that notes what it reads, five rounds of it: no loop that waits. With {@code two}, a field that never changes too. */
    public static String notes(boolean two) throws InterruptedException {
        first = 0;
        Thread t = new Thread(() -> first = 1);
        t.start();
        StringBuilder saw = new StringBuilder();
        for (int i = 0; i < 5; i++) {
            saw.append(first);
            if (two) {
                saw.append(second);
            }
        }
        t.join();
        return saw.toString();
    }
}

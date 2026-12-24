package examples.timing;

/**
 * A worker holds a lease while it does a batch of work, then commits. A watchdog revokes the lease
 * once it is older than its term. In real time the batch takes time, so the lease can run out
 * mid-batch, and a worker that doesn't check before committing commits without it. Under virtual
 * time that only shows if time may pass while the worker loops ({@code Builder.timePasses}):
 * otherwise the watchdog's sleep ends only when the worker has nothing left to do.
 *
 * <ul>
 *   <li>CHECKED: the worker checks the lease is still its own, and commits on what it saw.
 *   <li>UNCHECKED: it assumes the batch is quicker than the term.
 *   <li>CHECK_THEN_ACT: it checks, then looks again as it commits: the lease can run out in
 *       between.
 * </ul>
 */
public final class Lease {
    private Lease() {}

    static volatile boolean held;

    public static String scenario(String variant) throws InterruptedException {
        boolean checked = !variant.equals("UNCHECKED");
        boolean lookAgain = variant.equals("CHECK_THEN_ACT");
        held = true;
        String[] result = new String[1];
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(100); // The lease's term.
            } catch (InterruptedException e) {
                return;
            }
            held = false;
        }, "watchdog");
        Thread worker = new Thread(() -> {
            long sum = 0;
            for (int i = 0; i < 200; i++) {
                sum += i; // The batch.
            }
            boolean still = held;
            if (checked && !still) {
                result[0] = "lease lost, nothing committed";
            } else {
                for (int i = 0; lookAgain && i < 20; i++) {
                    sum += i; // Preparing the commit.
                }
                boolean at = lookAgain ? held : still;
                result[0] = at ? "committed under the lease" : "committed WITHOUT the lease";
            }
        }, "worker");
        watchdog.start();
        worker.start();
        worker.join();
        watchdog.interrupt();
        watchdog.join();
        return result[0];
    }
}

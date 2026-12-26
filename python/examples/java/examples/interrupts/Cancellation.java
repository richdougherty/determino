package examples.interrupts;

/** Stopping a worker by interrupting it: the standard cancellation protocol, and how it's broken. */
public final class Cancellation {
    public enum Bug {
        NONE,
        /** Catches InterruptedException and carries on without restoring the status: the cancel is lost. */
        SWALLOW,
        /** Restores the status but loops on a check that clears it (Thread.interrupted()) before the catch is reached again. */
        CLEARS_THEN_CONTINUES
    }

    /** The worker does units of (interruptible) work until cancelled; main cancels it after a while. */
    public static String scenario(String bug) throws InterruptedException {
        Bug b = Bug.valueOf(bug);
        int[] units = {0};
        Thread worker = new Thread(() -> work(b, units), "worker");
        worker.start();
        Thread.sleep(25);
        worker.interrupt();
        worker.join();
        return "stopped";
    }

    private static void work(Bug bug, int[] units) {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                Thread.sleep(10); // A unit of work that blocks.
                units[0]++;
            } catch (InterruptedException e) {
                switch (bug) {
                    case SWALLOW -> {
                        // Bug: the status was cleared when the exception was thrown.
                    }
                    case CLEARS_THEN_CONTINUES -> {
                        Thread.currentThread().interrupt();
                        Thread.interrupted(); // "Just checking", which clears it again.
                    }
                    default -> Thread.currentThread().interrupt(); // Restore it: the loop sees it and stops.
                }
            }
        }
    }
}

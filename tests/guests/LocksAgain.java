/** Two locks, taken by a helper before another thread is started, which takes them the other way round, and, if asked, again after that. */
public class LocksAgain {
    static final Object ledger = new Object(), journal = new Object();

    public static void main(String[] args) throws Exception {
        for (int i = 0; i < 3; i++) {
            works();
        }
        Thread other = new Thread(() -> {
            synchronized (journal) {
                synchronized (ledger) {
                    ledger.notify();
                }
            }
        }, "other");
        other.start();
        if (args[0].equals("again")) {
            works();
        }
        other.join();
        if (args[0].equals("after")) {
            works();
        }
        System.out.println("closed");
    }

    static void works() {
        synchronized (ledger) {
            synchronized (journal) {
                journal.notify();
            }
        }
    }
}

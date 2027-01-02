/** Two locks, taken by a helper before another thread is started, which takes them the other way round, and, if asked, again after that. */
public class LocksAgain {
    static final Object ledger = new Object(), journal = new Object(), office = new Object();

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
        switch (args[0]) {
            case "again", "between" -> works();
            case "guarded" -> {
                synchronized (office) {
                    works();
                }
            }
            default -> {}
        }
        other.join();
        if (args[0].equals("between")) {
            new Thread(() -> {}, "last").start();
        }
        if (!args[0].equals("again")) {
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

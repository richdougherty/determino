import java.util.concurrent.locks.ReentrantLock;

/** Threads that take two locks in opposite orders, which only the first two ways can end in a deadlock. */
public class LockOrder {
    static final Object ledger = new Object(), journal = new Object(), office = new Object();
    static final ReentrantLock doors = new ReentrantLock(), windows = new ReentrantLock();

    public static void main(String[] args) throws Exception {
        String way = args[0];
        Thread one = new Thread(() -> first(way), "one"), two = new Thread(() -> second(way), "two");
        one.start();
        if (way.equals("joined")) {
            one.join();
        }
        two.start();
        one.join();
        two.join();
        System.out.println("closed");
    }

    static void first(String way) {
        switch (way) {
            case "locks" -> {
                doors.lock();
                windows.lock();
                windows.unlock();
                doors.unlock();
            }
            case "tried" -> {
                doors.lock();
                if (windows.tryLock()) {
                    windows.unlock();
                }
                doors.unlock();
            }
            case "guarded" -> {
                synchronized (office) {
                    ledgerFirst();
                }
            }
            default -> ledgerFirst();
        }
    }

    static void second(String way) {
        switch (way) {
            case "locks", "tried" -> {
                windows.lock();
                doors.lock();
                doors.unlock();
                windows.unlock();
            }
            case "guarded" -> {
                synchronized (office) {
                    journalFirst();
                }
            }
            case "same" -> ledgerFirst();
            default -> journalFirst();
        }
    }

    static void ledgerFirst() {
        synchronized (ledger) {
            synchronized (journal) {
                journal.notify();
            }
        }
    }

    static void journalFirst() {
        synchronized (journal) {
            synchronized (ledger) {
                ledger.notify();
            }
        }
    }
}

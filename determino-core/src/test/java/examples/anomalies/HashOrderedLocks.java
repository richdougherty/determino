package examples.anomalies;

/**
 * Two transfers in opposite directions that order their locks by identity hash, with no tie-breaker for equal hashes
 * (the shape <em>Java Concurrency in Practice</em> 10.1.2 warns of). Correct while hashes are unique; when the two
 * accounts' hashes are equal, each thread takes its own "from" first, and the two can deadlock.
 */
public final class HashOrderedLocks {
    private HashOrderedLocks() {}

    static final class Account {
        int balance = 100;
    }

    static void transfer(Account from, Account to, int amount) {
        Account first = from;
        Account second = to;
        if (System.identityHashCode(from) > System.identityHashCode(to)) {
            first = to;
            second = from;
        }
        synchronized (first) {
            synchronized (second) {
                from.balance -= amount;
                to.balance += amount;
            }
        }
    }

    public static String run() throws InterruptedException {
        Account a = new Account();
        Account b = new Account();
        Thread t1 = new Thread(() -> transfer(a, b, 10));
        Thread t2 = new Thread(() -> transfer(b, a, 20));
        t1.start();
        t2.start();
        t1.join();
        t2.join();
        return a.balance + " " + b.balance + (System.identityHashCode(a) == System.identityHashCode(b) ? " same" : "");
    }
}

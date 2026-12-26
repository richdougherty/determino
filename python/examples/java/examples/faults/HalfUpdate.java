package examples.faults;

import java.util.ArrayList;
import java.util.List;

/**
 * Transfers between two accounts, each recorded in a history. If recording allocates after the
 * debit and before the credit, an {@code OutOfMemoryError} there loses money: the classic
 * half-updated state. Callers survive the error and carry on, so the damage is visible.
 */
public final class HalfUpdate {
    public enum Bug {
        NONE,
        /** Debit, then allocate the history record, then credit. */
        ALLOCATE_MIDWAY,
        /** Allocates midway but rolls the debit back on any error: also correct. */
        ROLLBACK
    }

    record Record(int amount) {}

    private int a = 100;
    private int b = 100;
    private final List<Record> history = new ArrayList<>();

    synchronized void transfer(Bug bug, int amount) {
        switch (bug) {
            case NONE -> {
                Record r = new Record(amount); // Everything that can fail, first.
                a -= amount;
                b += amount;
                history.add(r);
            }
            case ALLOCATE_MIDWAY -> {
                a -= amount;
                history.add(new Record(amount));
                b += amount;
            }
            case ROLLBACK -> {
                a -= amount;
                try {
                    history.add(new Record(amount));
                } catch (Throwable t) {
                    a += amount;
                    throw t;
                }
                b += amount;
            }
        }
    }

    public static String scenario(String bug) throws InterruptedException {
        Bug v = Bug.valueOf(bug);
        HalfUpdate accounts = new HalfUpdate();
        Runnable teller = () -> {
            for (int i = 0; i < 3; i++) {
                try {
                    accounts.transfer(v, 10);
                } catch (OutOfMemoryError e) {
                    // This transfer failed; the next may not.
                }
            }
        };
        Thread t1 = new Thread(teller, "t1");
        Thread t2 = new Thread(teller, "t2");
        t1.start();
        t2.start();
        t1.join();
        t2.join();
        synchronized (accounts) {
            return "total=" + (accounts.a + accounts.b);
        }
    }
}

package examples.interrupts;

/**
 * Two threads move money between two accounts; each transfer withdraws, writes an audit record
 * (interruptible I/O), then deposits. Nothing in the program interrupts anything: run it with
 * injected interrupts, which arrive as an executor's shutdownNow() or a cancel(true) would. A
 * transfer interrupted halfway must not lose money.
 */
public final class Transfer {
    public enum Bug {
        NONE,
        /** The interrupted transfer propagates without undoing its withdrawal. */
        NO_ROLLBACK,
        /** Rolls back, but deposits the refund outside the lock. */
        UNLOCKED_ROLLBACK
    }

    private final Bug bug;
    private int a = 100;
    private int b = 100;

    private Transfer(Bug bug) {
        this.bug = bug;
    }

    private void transfer(boolean aToB, int amount) throws InterruptedException {
        synchronized (this) {
            if (aToB) {
                a -= amount;
            } else {
                b -= amount;
            }
        }
        try {
            audit(); // Interruptible.
        } catch (InterruptedException e) {
            switch (bug) {
                case NO_ROLLBACK -> {}
                case UNLOCKED_ROLLBACK -> {
                    int refunded = aToB ? a + amount : b + amount; // Read...
                    Thread.yield();
                    if (aToB) {
                        a = refunded;                              // ...then write, unlocked.
                    } else {
                        b = refunded;
                    }
                }
                default -> {
                    synchronized (this) {
                        if (aToB) {
                            a += amount;
                        } else {
                            b += amount;
                        }
                    }
                }
            }
            throw e;
        }
        synchronized (this) {
            if (aToB) {
                b += amount;
            } else {
                a += amount;
            }
        }
    }

    private static void audit() throws InterruptedException {
        Thread.sleep(1);
    }

    public static String scenario(String bug) throws InterruptedException {
        Transfer bank = new Transfer(Bug.valueOf(bug));
        Runnable mover = () -> {
            for (int i = 0; i < 3; i++) {
                try {
                    bank.transfer(Thread.currentThread().getName().equals("t1"), 10);
                } catch (InterruptedException e) {
                    return; // Cancelled: stop transferring.
                }
            }
        };
        Thread t1 = new Thread(mover, "t1");
        Thread t2 = new Thread(mover, "t2");
        t1.start();
        t2.start();
        joinUninterruptibly(t1);
        joinUninterruptibly(t2);
        synchronized (bank) {
            return "total=" + (bank.a + bank.b);
        }
    }

    private static void joinUninterruptibly(Thread t) {
        while (true) {
            try {
                t.join();
                return;
            } catch (InterruptedException e) {
                // main isn't cancellable here; keep waiting.
            }
        }
    }
}

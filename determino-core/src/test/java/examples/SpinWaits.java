package examples;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Threads that wait in a loop for a flag another sets, or for a lock: with a fence, a volatile read, or an atomic update. */
public class SpinWaits {
    static int ready;
    static volatile int volatileReady;

    private static String waits(Runnable waiter) throws InterruptedException {
        Thread a = new Thread(waiter);
        Thread b = new Thread(() -> {
            volatileReady = 1;
            ready = 1;
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return "done";
    }

    public static String volatileRead() throws InterruptedException {
        return waits(() -> {
            while (volatileReady == 0) {
                // Spin.
            }
        });
    }

    public static String fullFence() throws InterruptedException {
        return waits(() -> {
            while (ready == 0) {
                VarHandle.fullFence();
            }
        });
    }

    public static String acquireFence() throws InterruptedException {
        return waits(() -> {
            while (ready == 0) {
                VarHandle.acquireFence();
            }
        });
    }

    public static String loadLoadFence() throws InterruptedException {
        return waits(() -> {
            while (ready == 0) {
                VarHandle.loadLoadFence();
            }
        });
    }

    public static String releaseFence() throws InterruptedException {
        return waits(() -> {
            while (volatileReady == 0) {
                VarHandle.releaseFence();
            }
        });
    }

    /** Two threads wait for a third, each fencing: neither's fences are what the other waits for. */
    public static String twoWait() throws InterruptedException {
        Thread other = new Thread(() -> {
            while (ready == 0) {
                VarHandle.fullFence();
            }
        });
        other.start();
        String s = fullFence();
        other.join();
        return s;
    }

    /** Two threads wait for a flag set under a lock, each looking at it under the lock. */
    public static String twoPollUnderALock() throws InterruptedException {
        Runnable polls = () -> {
            while (true) {
                synchronized (SpinWaits.class) {
                    if (ready != 0) {
                        break;
                    }
                }
            }
        };
        return twoTake(polls, () -> {
            synchronized (SpinWaits.class) {
                ready = 1;
            }
        });
    }

    /** As {@link #twoPollUnderALock}, on a lock that was waited on, which HotSpot leaves in another way. */
    public static String twoPollUnderAnInflatedLock() throws InterruptedException {
        synchronized (SpinWaits.class) {
            SpinWaits.class.wait(1);
        }
        return twoPollUnderALock();
    }

    private static synchronized boolean isReady() {
        return ready != 0;
    }

    /** As {@link #twoPollUnderALock}, by a synchronized method called with the lock held already. */
    public static String twoPollUnderALockHeldTwice() throws InterruptedException {
        Runnable polls = () -> {
            while (true) {
                synchronized (SpinWaits.class) {
                    if (isReady()) {
                        break;
                    }
                }
            }
        };
        return twoTake(polls, () -> {
            synchronized (SpinWaits.class) {
                ready = 1;
            }
        });
    }

    private static int turns;

    /** A loop that counts under a lock isn't waiting, whatever else it looks at: it ends by itself. */
    public static String countsUnderALock() throws InterruptedException {
        Runnable counts = () -> {
            while (true) {
                synchronized (SpinWaits.class) {
                    if (ready != 0 || ++turns >= 20) {
                        break;
                    }
                }
            }
        };
        return twoTake(counts, () -> {});
    }

    private static final AtomicInteger LOCK = new AtomicInteger(1);

    /** Two threads take a lock in turn, once a third, started last, lets it go. */
    public static String twoWaitForALock() throws InterruptedException {
        return twoTake(
                () -> {
                    while (!LOCK.compareAndSet(0, 1)) {
                        // Spin.
                    }
                    LOCK.set(0);
                },
                () -> LOCK.set(0));
    }

    private static final AtomicBoolean TAKEN = new AtomicBoolean(true);

    /** As {@link #twoWaitForALock}, with a test-and-set. */
    public static String twoTestAndSet() throws InterruptedException {
        return twoTake(
                () -> {
                    while (TAKEN.getAndSet(true)) {
                        // Spin.
                    }
                    TAKEN.set(false);
                },
                () -> TAKEN.set(false));
    }

    private static final VarHandle HOLDER;
    private static final Object NOBODY = new Object();
    private static final Object SOMEBODY = new Object();
    private static volatile Object holder = SOMEBODY;

    static {
        try {
            HOLDER = MethodHandles.lookup().findStaticVarHandle(SpinWaits.class, "holder", Object.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** As {@link #twoTestAndSet}, with a VarHandle and a reference. */
    public static String twoTestAndSetByHandle() throws InterruptedException {
        return twoTake(
                () -> {
                    while (HOLDER.getAndSet(SOMEBODY) != NOBODY) {
                        // Spin.
                    }
                    holder = NOBODY;
                },
                () -> holder = NOBODY);
    }

    private static final AtomicInteger SAME = new AtomicInteger(1);

    /**
     * A get-and-set that puts back the value it found, but tells whoever reads it of the plain write before it: a waiter that
     * looks at both, and may have seen the old {@code ready}, is not left standing.
     */
    public static String toldByTheSameValue() throws InterruptedException {
        Thread a = new Thread(() -> {
            while (SAME.getAcquire() == 0 || ready == 0) {
                // Spin.
            }
        });
        Thread b = new Thread(() -> {
            ready = 1;
            SAME.getAndSet(1);
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return "done";
    }

    private static String twoTake(Runnable takes, Runnable letsGo) throws InterruptedException {
        Thread a = new Thread(takes);
        Thread b = new Thread(takes);
        Thread c = new Thread(letsGo);
        a.start();
        b.start();
        c.start();
        a.join();
        b.join();
        c.join();
        return "done";
    }
}

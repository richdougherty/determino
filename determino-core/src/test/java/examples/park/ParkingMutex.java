package examples.park;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

/**
 * A mutex built on a CAS'd state word and LockSupport, a tiny cousin of AbstractQueuedSynchronizer.
 * Waiters push a node and park; unlock() frees the state, then takes every waiting node and
 * unparks it, and the woken threads compete again (re-enqueueing if they lose).
 */
public final class ParkingMutex {
    public enum Bug {
        NONE,
        /** unlock() wakes the waiters before freeing the state: they fail their CAS, park, and nobody wakes them. */
        UNPARK_BEFORE_RELEASE,
        /** A waiter pushes its node once; woken but beaten to the lock, it parks with no node on the stack. */
        NO_REPUSH
    }

    private static final class Node {
        final Thread thread;
        Node next;

        Node(Thread thread) {
            this.thread = thread;
        }
    }

    private final Bug bug;
    private final AtomicInteger state = new AtomicInteger();
    private final AtomicReference<Node> waiters = new AtomicReference<>();

    public ParkingMutex(Bug bug) {
        this.bug = bug;
    }

    public void lock() {
        boolean pushed = false;
        while (true) {
            if (state.compareAndSet(0, 1)) {
                return;
            }
            if (!pushed || bug != Bug.NO_REPUSH) {
                push(new Node(Thread.currentThread()));
                pushed = true;
            }
            if (state.compareAndSet(0, 1)) {
                return;
            }
            LockSupport.park(this);
        }
    }

    public void unlock() {
        if (bug == Bug.UNPARK_BEFORE_RELEASE) {
            wakeAll();
            state.set(0);
        } else {
            state.set(0);
            wakeAll();
        }
    }

    private void push(Node node) {
        do {
            node.next = waiters.get();
        } while (!waiters.compareAndSet(node.next, node));
    }

    private void wakeAll() {
        for (Node n = waiters.getAndSet(null); n != null; n = n.next) {
            LockSupport.unpark(n.thread);
        }
    }

    private static int counter;

    /** Three threads each increment a plain counter under the mutex, a few times. */
    public static String scenario(String bug) throws InterruptedException {
        ParkingMutex mutex = new ParkingMutex(Bug.valueOf(bug));
        Runnable work = () -> {
            for (int i = 0; i < 3; i++) {
                mutex.lock();
                try {
                    counter++;
                } finally {
                    mutex.unlock();
                }
            }
        };
        Thread[] threads = {new Thread(work, "t1"), new Thread(work, "t2"), new Thread(work, "t3")};
        for (Thread t : threads) {
            t.start();
        }
        for (Thread t : threads) {
            t.join();
        }
        return "counter=" + counter;
    }
}

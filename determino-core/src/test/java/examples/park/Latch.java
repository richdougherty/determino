package examples.park;

import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

/**
 * A one-shot latch built directly on LockSupport, the way FutureTask and CompletableFuture's
 * waiters are: waiting threads push a node onto a lock-free stack and park until released; the
 * releaser sets {@code done}, takes the whole stack and unparks everyone on it.
 *
 * <p>Correct code pushes its node <em>before</em> its final check of {@code done}, and parks in a
 * loop. The known ways to get it wrong are the {@link Bug}s.
 */
public final class Latch {
    public enum Bug {
        NONE,
        /** Parks once instead of in a loop: a spurious wakeup lets await() return early. */
        NO_LOOP,
        /** Checks done before pushing its node and not again after: a release in between is a lost wakeup. */
        LOST_WAKEUP,
        /** done is a plain field: a woken waiter may not see it, park again, and never wake. */
        PLAIN_DONE
    }

    private static final class Node {
        final Thread thread;
        Node next;

        Node(Thread thread) {
            this.thread = thread;
        }
    }

    private final Bug bug;
    private final AtomicReference<Node> waiters = new AtomicReference<>();
    private volatile boolean done;
    private boolean plainDone;

    public Latch(Bug bug) {
        this.bug = bug;
    }

    public boolean isDone() {
        return bug == Bug.PLAIN_DONE ? plainDone : done;
    }

    public void release() {
        if (bug == Bug.PLAIN_DONE) {
            plainDone = true;
        } else {
            done = true;
        }
        for (Node n = waiters.getAndSet(null); n != null; n = n.next) {
            LockSupport.unpark(n.thread);
        }
    }

    public void await() {
        boolean doneBeforePush = isDone();
        if (doneBeforePush) {
            return;
        }
        Node node = new Node(Thread.currentThread());
        do {
            node.next = waiters.get();
        } while (!waiters.compareAndSet(node.next, node));
        switch (bug) {
            case NO_LOOP -> {
                if (!isDone()) {
                    LockSupport.park(this);
                }
            }
            case LOST_WAKEUP -> {
                if (!doneBeforePush) { // A stale check: released between it and the push? Nobody will unpark us.
                    do {
                        LockSupport.park(this);
                    } while (!isDone());
                }
            }
            default -> {
                while (!isDone()) {
                    LockSupport.park(this);
                }
            }
        }
    }

    /** Two waiters ("w1", "w2") and a releaser. Each waiter reports whether the latch was done when it returned. */
    public static String scenario(String bug) throws InterruptedException {
        Latch latch = new Latch(Bug.valueOf(bug));
        String[] seen = new String[2];
        Thread w1 = new Thread(() -> {
            latch.await();
            seen[0] = latch.isDone() ? "ok" : "early";
        }, "w1");
        Thread w2 = new Thread(() -> {
            latch.await();
            seen[1] = latch.isDone() ? "ok" : "early";
        }, "w2");
        Thread releaser = new Thread(latch::release, "releaser");
        w1.start();
        w2.start();
        releaser.start();
        w1.join();
        w2.join();
        releaser.join();
        return seen[0] + " " + seen[1];
    }
}

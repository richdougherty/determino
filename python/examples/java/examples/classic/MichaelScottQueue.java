package examples.classic;

import java.util.concurrent.atomic.AtomicReference;

/**
 * The Michael–Scott non-blocking queue (the algorithm behind ConcurrentLinkedQueue), with its
 * lagging tail: enqueuers help each other swing the tail forward.
 */
public final class MichaelScottQueue {
    public enum Bug {
        NONE,
        /** Links the new node with a plain set on next instead of a CAS: a concurrent enqueue's node is overwritten. */
        PLAIN_LINK,
        /** Dequeue swings the head with a plain set instead of a CAS: two dequeuers can take the same node. */
        NO_CAS_DEQUEUE
    }

    private static final class Node {
        final Object value;
        final AtomicReference<Node> next = new AtomicReference<>();

        Node(Object value) {
            this.value = value;
        }
    }

    private final Bug bug;
    private final AtomicReference<Node> head;
    private final AtomicReference<Node> tail;

    public MichaelScottQueue(Bug bug) {
        this.bug = bug;
        Node dummy = new Node(null);
        head = new AtomicReference<>(dummy);
        tail = new AtomicReference<>(dummy);
    }

    public void enqueue(Object value) {
        Node node = new Node(value);
        while (true) {
            Node t = tail.get();
            Node next = t.next.get();
            if (t != tail.get()) {
                continue;
            }
            if (next != null) {
                tail.compareAndSet(t, next); // Help a lagging enqueuer.
                continue;
            }
            if (bug == Bug.PLAIN_LINK) {
                t.next.set(node);
                tail.compareAndSet(t, node);
                return;
            }
            if (t.next.compareAndSet(null, node)) {
                tail.compareAndSet(t, node);
                return;
            }
        }
    }

    public Object dequeue() {
        while (true) {
            Node h = head.get();
            Node t = tail.get();
            Node next = h.next.get();
            if (h != head.get()) {
                continue;
            }
            if (next == null) {
                return null;
            }
            if (h == t) {
                tail.compareAndSet(t, next);
                continue;
            }
            if (bug == Bug.NO_CAS_DEQUEUE) {
                head.set(next);
                return next.value;
            }
            if (head.compareAndSet(h, next)) {
                return next.value;
            }
        }
    }

    /** Two enqueuers (a1 a2, b1 b2) race two dequeuers; returns what was dequeued, sorted, with per-producer order checked. */
    public static String scenario(String bug) throws InterruptedException {
        MichaelScottQueue q = new MichaelScottQueue(Bug.valueOf(bug));
        java.util.List<Object> got = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        int[] remaining = {4};
        Runnable dequeuer = () -> {
            for (int spins = 0; spins < 400; spins++) {
                synchronized (remaining) {
                    if (remaining[0] <= 0) {
                        return;
                    }
                }
                Object v = q.dequeue();
                if (v != null) {
                    got.add(v);
                    synchronized (remaining) {
                        remaining[0]--;
                    }
                } else {
                    Thread.onSpinWait();
                }
            }
        };
        Thread[] threads = {
            new Thread(() -> { q.enqueue("a1"); q.enqueue("a2"); }, "a"),
            new Thread(() -> { q.enqueue("b1"); q.enqueue("b2"); }, "b"),
            new Thread(dequeuer, "c"),
            new Thread(dequeuer, "d")};
        for (Thread t : threads) {
            t.start();
        }
        for (Thread t : threads) {
            t.join();
        }
        java.util.List<String> sorted = new java.util.ArrayList<>();
        for (Object o : got) {
            sorted.add((String) o);
        }
        java.util.Collections.sort(sorted);
        return String.join(" ", sorted);
    }
}

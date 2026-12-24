package examples.queues;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/**
 * A single-producer single-consumer bounded ring buffer in the style of JCTools' SpscArrayQueue
 * (as used by Netty): plain stores into the slots, and the producer and consumer indices
 * published with release stores and read with acquires. The producer writes the element, then
 * publishes the new tail; the consumer reads the tail, then the element.
 */
public final class SpscRing {
    public enum Bug {
        NONE,
        /** The tail is published with a plain store: the consumer can see it before the element. */
        PLAIN_TAIL,
        /** The tail is published before the element is written. */
        TAIL_FIRST,
        /** The consumer reads the tail with a plain load: no acquire, so the element can be stale. */
        PLAIN_HEAD_READ
    }

    private static final VarHandle TAIL;
    private static final VarHandle HEAD;

    static {
        try {
            MethodHandles.Lookup l = MethodHandles.lookup();
            TAIL = l.findVarHandle(SpscRing.class, "tail", long.class);
            HEAD = l.findVarHandle(SpscRing.class, "head", long.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private final Bug bug;
    private final Object[] slots;
    private final int mask;
    private long tail; // Written by the producer only.
    private long head; // Written by the consumer only.

    public SpscRing(int capacity, Bug bug) {
        this.slots = new Object[capacity];
        this.mask = capacity - 1;
        this.bug = bug;
    }

    /** Producer only. Returns false if full. */
    public boolean offer(Object e) {
        long t = (long) TAIL.getOpaque(this);
        if (t - (long) HEAD.getAcquire(this) == slots.length) {
            return false;
        }
        int i = (int) (t & mask);
        if (bug == Bug.TAIL_FIRST) {
            TAIL.setRelease(this, t + 1);
            slots[i] = e;
        } else {
            slots[i] = e;
            if (bug == Bug.PLAIN_TAIL) {
                TAIL.set(this, t + 1);
            } else {
                TAIL.setRelease(this, t + 1);
            }
        }
        return true;
    }

    /** What poll() returns if a slot it is entitled to read is empty: only a broken queue can do that. */
    public static final String STALE = "?";

    /** Consumer only. Returns null if empty. */
    public Object poll() {
        long h = (long) HEAD.getOpaque(this);
        long t = bug == Bug.PLAIN_HEAD_READ ? (long) TAIL.get(this) : (long) TAIL.getAcquire(this);
        if (h == t) {
            return null;
        }
        int i = (int) (h & mask);
        Object e = slots[i];
        slots[i] = null;
        HEAD.setRelease(this, h + 1);
        return e == null ? STALE : e;
    }

    /** A producer sends 1..6 through a ring of 2 slots; the consumer reports what it received. */
    public static String scenario(String bug) throws InterruptedException {
        SpscRing ring = new SpscRing(2, Bug.valueOf(bug));
        Thread producer = new Thread(() -> {
            for (int i = 1; i <= 6; i++) {
                while (!ring.offer(i)) {
                    Thread.onSpinWait();
                }
            }
        }, "producer");
        StringBuilder got = new StringBuilder();
        Thread consumer = new Thread(() -> {
            for (int received = 0; received < 6; ) {
                Object e = ring.poll();
                if (e == null) {
                    Thread.onSpinWait();
                    continue;
                }
                got.append(e);
                received++;
            }
        }, "consumer");
        producer.start();
        consumer.start();
        producer.join();
        consumer.join();
        return got.toString();
    }

}

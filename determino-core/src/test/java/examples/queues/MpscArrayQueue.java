/*
 * Derived from JCTools' MpscArrayQueue (https://github.com/JCTools/JCTools), licensed under the
 * Apache License 2.0. Cut down and modified.
 */
package examples.queues;

import java.lang.reflect.Field;
import sun.misc.Unsafe;

/**
 * JCTools' MpscArrayQueue (Netty's event-loop task queue), cut down to its algorithm and written
 * against sun.misc.Unsafe as JCTools does:
 * <ul>
 *   <li>producers claim a slot by CASing the producer index, then write the element into it with
 *       an ordered (release) store;
 *   <li>the consumer reads the slot with a volatile load; if it's still null but the producer
 *       index has moved past it, a producer is between its claim and its store, so it spins;
 *   <li>the consumer clears the slot, then publishes the new consumer index with an ordered store,
 *       which is what tells producers the slot may be reused.
 * </ul>
 * Elements are boxes with a plain field, so a missing release shows up as a stale value.
 */
public final class MpscArrayQueue {
    public enum Bug {
        NONE,
        /** The element is stored into its slot with a plain store: the consumer can see the box but not its value. */
        PLAIN_ELEMENT_STORE,
        /** The consumer assumes the slot is filled once the producer index has moved: it can take a null. */
        NO_SPIN_ON_NULL,
        /** The consumer publishes the new consumer index before clearing the slot: a wrapped-around producer's element is wiped. */
        INDEX_BEFORE_CLEAR,
        /** Producers bump the index with a read and a write instead of a CAS: two producers claim the same slot. */
        NON_ATOMIC_CLAIM
    }

    public static final class Box {
        String value; // Plain: published by the release store into the slot.

        Box(String value) {
            this.value = value;
        }
    }

    private static final Unsafe U;
    private static final long P_INDEX;
    private static final long C_INDEX;
    private static final long BASE;
    private static final int SHIFT;

    static {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            U = (Unsafe) f.get(null);
            P_INDEX = U.objectFieldOffset(MpscArrayQueue.class.getDeclaredField("producerIndex"));
            C_INDEX = U.objectFieldOffset(MpscArrayQueue.class.getDeclaredField("consumerIndex"));
            BASE = U.arrayBaseOffset(Object[].class);
            SHIFT = 31 - Integer.numberOfLeadingZeros(U.arrayIndexScale(Object[].class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private final Bug bug;
    private final Object[] buffer;
    private final long mask;
    private volatile long producerIndex;
    private volatile long consumerIndex;

    public MpscArrayQueue(int capacity, Bug bug) {
        this.buffer = new Object[capacity];
        this.mask = capacity - 1;
        this.bug = bug;
    }

    private long offset(long index) {
        return BASE + ((index & mask) << SHIFT);
    }

    public boolean offer(Box e) {
        long pIndex;
        while (true) {
            pIndex = U.getLongVolatile(this, P_INDEX);
            if (pIndex - U.getLongVolatile(this, C_INDEX) >= buffer.length) {
                return false; // Full.
            }
            if (bug == Bug.NON_ATOMIC_CLAIM) {
                U.putLongVolatile(this, P_INDEX, pIndex + 1);
                break;
            }
            if (U.compareAndSwapLong(this, P_INDEX, pIndex, pIndex + 1)) {
                break;
            }
        }
        if (bug == Bug.PLAIN_ELEMENT_STORE) {
            U.putObject(buffer, offset(pIndex), e);
        } else {
            U.putOrderedObject(buffer, offset(pIndex), e);
        }
        return true;
    }

    /** Consumer only. Null if empty. */
    public Box poll() {
        long cIndex = U.getLong(this, C_INDEX); // Only the consumer writes it.
        long offset = offset(cIndex);
        Object e = U.getObjectVolatile(buffer, offset);
        if (e == null) {
            if (cIndex == U.getLongVolatile(this, P_INDEX)) {
                return null; // Empty.
            }
            if (bug != Bug.NO_SPIN_ON_NULL) {
                do {
                    Thread.onSpinWait();
                    e = U.getObjectVolatile(buffer, offset);
                } while (e == null);
            }
        }
        if (bug == Bug.INDEX_BEFORE_CLEAR) {
            U.putOrderedLong(this, C_INDEX, cIndex + 1);
            U.putObject(buffer, offset, null);
        } else {
            U.putObject(buffer, offset, null);
            U.putOrderedLong(this, C_INDEX, cIndex + 1);
        }
        return e == null ? new Box("null") : (Box) e;
    }

    /** Two producers send a1..a3 and b1..b3 through two slots; one consumer takes six. */
    public static String scenario(String bug) throws InterruptedException {
        MpscArrayQueue q = new MpscArrayQueue(2, Bug.valueOf(bug));
        Thread a = new Thread(() -> produce(q, "a"), "a");
        Thread b = new Thread(() -> produce(q, "b"), "b");
        StringBuilder got = new StringBuilder();
        Thread consumer = new Thread(() -> {
            for (int n = 0; n < 6; ) {
                Box e = q.poll();
                if (e == null) {
                    Thread.onSpinWait();
                    continue;
                }
                got.append(e.value).append(' ');
                n++;
            }
        }, "consumer");
        a.start();
        b.start();
        consumer.start();
        a.join();
        b.join();
        consumer.join();
        String all = got.toString().trim();
        boolean ok = all.replaceAll("b\\d ?", "").trim().equals("a1 a2 a3")
                && all.replaceAll("a\\d ?", "").trim().equals("b1 b2 b3");
        return ok ? "ok" : all;
    }

    private static void produce(MpscArrayQueue q, String name) {
        for (int i = 1; i <= 3; i++) {
            while (!q.offer(new Box(name + i))) {
                Thread.onSpinWait();
            }
        }
    }
}

package examples.spin;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicReferenceArray;
import sun.misc.Unsafe;

/**
 * Spin loops with no hint that store what they read to a local each time round: the shape of JCTools' and Caffeine's
 * {@code BaseMpscLinkedArrayQueue.poll}, {@code do { e = lvElement(buffer, offset); } while (e == null);}. The local is
 * written before it is read in every iteration, so nothing carries over from one turn to the next: the loop only looks.
 * The main thread spins for an element a thread it has just started stores.
 */
public class StoreSpins {
    private static final Unsafe U;
    private static final long BASE;
    private static final VarHandle ELEMENTS = MethodHandles.arrayElementVarHandle(Object[].class);
    private static final VarHandle INDEX;

    static {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            U = (Unsafe) f.get(null);
            BASE = U.arrayBaseOffset(Object[].class);
            INDEX = MethodHandles.lookup().findVarHandle(StoreSpins.class, "producerIndex", long.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static volatile Object ref;
    static volatile long count;
    static final Object[] buffer = new Object[4];
    static final AtomicReferenceArray<Object> atomics = new AtomicReferenceArray<>(4);
    volatile long producerIndex;
    long consumerIndex;

    static volatile int permits;

    /** Semaphore.tryAcquire's shape: a compare-and-set loop, entered on every call, that gives up when there is none. */
    static boolean tryTake() {
        for (;;) {
            int available = permits;
            if (available <= 0) {
                return false;
            }
            if (PERMITS.compareAndSet(available, available - 1)) {
                return true;
            }
        }
    }

    static final VarHandle PERMITS;

    static {
        try {
            PERMITS = MethodHandles.lookup().findStaticVarHandle(StoreSpins.class, "permits", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static Object lvRef() {
        return ref;
    }

    /** As Caffeine's and JCTools' {@code lvElement}: a volatile read of an array element through a static helper. */
    static Object lvElement(Object[] buffer, long offset) {
        return ELEMENTS.getVolatile(buffer, (int) offset);
    }

    static void store(String how, StoreSpins q) {
        switch (how) {
            case "varHandle", "caffeine" -> ELEMENTS.setRelease(buffer, 1, "x");
            case "unsafe" -> U.putOrderedObject(buffer, BASE + 1L * U.arrayIndexScale(Object[].class), "x");
            case "atomicArray" -> atomics.lazySet(1, "x");
            case "long" -> count = 1;
            case "tryTake" -> PERMITS.getAndAdd(1);
            default -> ref = "x";
        }
    }

    public static String run(String how) throws InterruptedException {
        ref = null;
        count = 0;
        permits = 0;
        buffer[1] = null;
        atomics.set(1, null);
        StoreSpins q = new StoreSpins();
        Thread producer = new Thread(() -> {
            INDEX.getAndAdd(q, 1L); // Claims the slot,
            store(how, q); // then fills it.
        }, "producer");
        producer.start();
        Object e;
        switch (how) {
            case "doWhile" -> {
                do {
                    e = ref;
                } while (e == null);
            }
            case "while" -> {
                while ((e = ref) == null) {
                }
            }
            case "helper" -> {
                do {
                    e = lvRef();
                } while (e == null);
            }
            case "varHandle" -> {
                do {
                    e = ELEMENTS.getVolatile(buffer, 1);
                } while (e == null);
            }
            case "unsafe" -> {
                long offset = BASE + 1L * U.arrayIndexScale(Object[].class);
                do {
                    e = U.getObjectVolatile(buffer, offset);
                } while (e == null);
            }
            case "atomicArray" -> {
                do {
                    e = atomics.get(1);
                } while (e == null);
            }
            case "long" -> {
                long v;
                do {
                    v = count;
                } while (v == 0);
                e = "x";
            }
            case "derived" -> {
                // Two locals, each written before it is read: the second computed from the first.
                int seen;
                do {
                    e = ref;
                    seen = e == null ? 0 : 1;
                } while (seen == 0);
            }
            case "caffeine" -> e = q.poll();
            case "tryTake" -> {
                // A spin round a call with a loop of its own inside, entered (and left) each time round.
                while (!tryTake()) {
                }
                e = "x";
            }
            default -> throw new IllegalArgumentException(how);
        }
        producer.join();
        return String.valueOf(e);
    }

    /** {@code BaseMpscLinkedArrayQueue.poll}, cut down: the producer has claimed the slot, so wait for its element. */
    Object poll() {
        Object[] buffer = StoreSpins.buffer;
        long index = consumerIndex;
        long offset = 1;
        Object e = lvElement(buffer, offset);
        if (e == null) {
            while (index == (long) INDEX.getVolatile(this)) {
                Thread.yield(); // Not claimed yet: the shape under test is the spin below, not this one.
            }
            do {
                e = lvElement(buffer, offset);
            } while (e == null);
        }
        consumerIndex = index + 1;
        return e;
    }
}

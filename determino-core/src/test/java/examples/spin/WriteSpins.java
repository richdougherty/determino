package examples.spin;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReference;
import sun.misc.Unsafe;

/**
 * Spin loops with no hint that write to shared memory every time round, always the same value: "I am waiting"
 * flags, a constant, the value just read back, through every kind of store (plain and volatile fields, array
 * elements, VarHandles in each set mode, the atomics' {@code set} and {@code lazySet}, Unsafe). The main thread waits
 * for {@code ref}, which a thread it has just started stores; each case ends "x" on a JVM. And loops that write
 * something different each time, which are not waiting ({@link #endless}), and a race on a flag rewritten while
 * waiting ({@link #race}).
 */
public class WriteSpins {
    private static final Unsafe U;
    private static final long STATE_OFFSET;
    private static final Object STATE_BASE;
    private static final VarHandle STATE, CELLS;

    static {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            U = (Unsafe) f.get(null);
            Field state = WriteSpins.class.getDeclaredField("state");
            STATE_OFFSET = U.staticFieldOffset(state);
            STATE_BASE = U.staticFieldBase(state);
            STATE = MethodHandles.lookup().findStaticVarHandle(WriteSpins.class, "state", int.class);
            CELLS = MethodHandles.arrayElementVarHandle(int[].class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static final Object SELF = new Object();
    static final Object OTHER = new Object();

    static volatile Object ref;
    static volatile boolean waiting;
    static boolean plainWaiting;
    static volatile int state;
    static long stamp;
    static Object owner;
    static volatile int count;
    static final int[] cells = new int[4];
    static final Object[] marks = new Object[4];
    static final AtomicInteger atomic = new AtomicInteger();
    static final AtomicReference<Object> atomicRef = new AtomicReference<>();
    static final AtomicIntegerArray atomicCells = new AtomicIntegerArray(4);

    static final class Box {
        boolean waiting;
        int spins;
    }

    static void reset() {
        ref = null;
        waiting = false;
        plainWaiting = false;
        state = 0;
        stamp = 0;
        owner = null;
        count = 0;
        cells[1] = 0;
        marks[1] = null;
        atomic.set(0);
        atomicRef.set(null);
        atomicCells.set(1, 0);
    }

    public static String run(String how) throws InterruptedException {
        reset();
        Thread producer = new Thread(() -> ref = "x", "producer");
        producer.start();
        Object e;
        Box box = new Box();
        switch (how) {
            case "volatileFlag" -> {
                while ((e = ref) == null) {
                    waiting = true;
                }
            }
            case "plainFlag" -> {
                while ((e = ref) == null) {
                    plainWaiting = true;
                }
            }
            case "instanceField" -> {
                while ((e = ref) == null) {
                    box.waiting = true;
                }
            }
            case "constant" -> {
                while ((e = ref) == null) {
                    state = 3;
                    stamp = 42L;
                }
            }
            case "sameRef" -> {
                while ((e = ref) == null) {
                    owner = SELF;
                }
            }
            case "readBack" -> {
                // Writes what it reads: the first write is the thread's own from then on.
                while ((e = ref) == null) {
                    state = state;
                }
            }
            case "intArray" -> {
                while ((e = ref) == null) {
                    cells[1] = 7;
                }
            }
            case "refArray" -> {
                while ((e = ref) == null) {
                    marks[1] = SELF;
                }
            }
            case "atomicSet" -> {
                while ((e = ref) == null) {
                    atomic.set(1);
                }
            }
            case "lazySet" -> {
                while ((e = ref) == null) {
                    atomic.lazySet(1);
                }
            }
            case "atomicRefLazySet" -> {
                while ((e = ref) == null) {
                    atomicRef.lazySet(SELF);
                }
            }
            case "atomicArraySet" -> {
                while ((e = ref) == null) {
                    atomicCells.lazySet(1, 5);
                }
            }
            case "setOpaque" -> {
                while ((e = ref) == null) {
                    STATE.setOpaque(1);
                }
            }
            case "setRelease" -> {
                while ((e = ref) == null) {
                    STATE.setRelease(1);
                }
            }
            case "setVolatile" -> {
                while ((e = ref) == null) {
                    STATE.setVolatile(1);
                }
            }
            case "arrayRelease" -> {
                while ((e = ref) == null) {
                    CELLS.setRelease(cells, 1, 9);
                }
            }
            case "unsafePut" -> {
                while ((e = ref) == null) {
                    U.putIntVolatile(STATE_BASE, STATE_OFFSET, 2);
                }
            }
            case "unsafeOrdered" -> {
                while ((e = ref) == null) {
                    U.putOrderedInt(STATE_BASE, STATE_OFFSET, 2);
                }
            }
            case "twoWrites" -> {
                while ((e = ref) == null) {
                    waiting = true;
                    cells[1] = 1;
                }
            }
            case "hinted" -> {
                while ((e = ref) == null) {
                    waiting = true;
                    Thread.onSpinWait();
                }
            }
            default -> throw new IllegalArgumentException(how);
        }
        waiting = false;
        producer.join();
        return String.valueOf(e);
    }

    /**
     * Loops that never end and write something different every time round: working, not waiting, so they never
     * stand aside (and no time passes). They end at the step limit.
     */
    public static String endless(String how) throws InterruptedException {
        reset();
        Thread other = new Thread(() -> ref = "x", "other");
        other.start();
        switch (how) {
            case "flip" -> {
                while (ref != "never") {
                    plainWaiting = !plainWaiting;
                }
            }
            case "alternate" -> {
                while (ref != "never") {
                    owner = owner == SELF ? OTHER : SELF;
                }
            }
            case "flipElement" -> {
                while (ref != "never") {
                    cells[1] = 1 - cells[1];
                }
            }
            case "flipAtomic" -> {
                while (ref != "never") {
                    atomic.lazySet(1 - atomic.get());
                }
            }
            default -> throw new IllegalArgumentException(how);
        }
        other.join();
        return "unreachable";
    }

    /**
     * Two threads write the same flag: each write of the waiting thread's after the other's is a change, though it
     * writes what it wrote before. The other thread waits for the flag to be set, clears it, and counts, three times;
     * the waiting thread sets it until the count is 3.
     */
    public static String handshake() throws InterruptedException {
        reset();
        Thread other = new Thread(() -> {
            for (int i = 1; i <= 3; i++) {
                while (!waiting) {
                }
                waiting = false;
                count = i;
            }
        }, "other");
        other.start();
        while (count < 3) {
            waiting = true;
        }
        other.join();
        return Integer.toString(count);
    }

    /**
     * A rewrite that races: the other thread clears the flag and reads it back, and sees it set only if the waiting
     * thread's next write (the same value as its last) comes in between. Both "true" and "false" are outcomes.
     */
    public static String race() throws InterruptedException {
        reset();
        waiting = false;
        boolean[] seen = new boolean[1];
        Thread other = new Thread(() -> {
            waiting = false;
            seen[0] = waiting;
            ref = "x";
        }, "other");
        other.start();
        while (ref == null) {
            waiting = true;
        }
        other.join();
        return Boolean.toString(seen[0]);
    }

    /**
     * A volatile flag set again and again with the same value, which the other thread's read acquires: what the
     * waiting thread wrote before its first write is visible after the read, whichever write the read sees.
     */
    public static String publish() throws InterruptedException {
        reset();
        int[] seen = new int[1];
        Thread other = new Thread(() -> {
            while (state == 0) {
            }
            seen[0] = cells[1];
            ref = "x";
        }, "other");
        other.start();
        cells[1] = 42;
        while (ref == null) {
            state = 1;
        }
        other.join();
        return Integer.toString(seen[0]);
    }
}

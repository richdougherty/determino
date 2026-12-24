package examples;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntUnaryOperator;
import sun.misc.Unsafe;

/** Atomic updates that write the value already there: writes all the same, which release what came before them. */
public class SameValueWrites {
    /** An int that starts at 0. */
    interface Cell {
        int getAndSet(int v);

        boolean compareAndSet(int expected, int v);
    }

    volatile int y;
    int x;

    static final VarHandle Y;
    static final VarHandle INTS = MethodHandles.arrayElementVarHandle(int[].class);
    static final VarHandle VIEW = MethodHandles.byteBufferViewVarHandle(int[].class, ByteOrder.BIG_ENDIAN);
    static final Unsafe U;
    static final long Y_AT;

    static {
        try {
            Y = MethodHandles.lookup().findVarHandle(SameValueWrites.class, "y", int.class);
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            U = (Unsafe) f.get(null);
            Y_AT = U.objectFieldOffset(SameValueWrites.class.getDeclaredField("y"));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private Cell cell(String kind) {
        return switch (kind) {
            case "atomic" -> {
                AtomicInteger a = new AtomicInteger();
                yield cell(a::getAndSet, a::compareAndSet);
            }
            case "atomicArray" -> {
                AtomicIntegerArray a = new AtomicIntegerArray(1);
                yield cell(v -> a.getAndSet(0, v), (e, v) -> a.compareAndSet(0, e, v));
            }
            case "updater" -> {
                AtomicIntegerFieldUpdater<SameValueWrites> u = AtomicIntegerFieldUpdater.newUpdater(SameValueWrites.class, "y");
                yield cell(v -> u.getAndSet(this, v), (e, v) -> u.compareAndSet(this, e, v));
            }
            case "field" -> cell(v -> (int) Y.getAndSet(this, v), (e, v) -> Y.compareAndSet(this, e, v));
            case "exchange" -> cell(v -> (int) Y.compareAndExchange(this, v, v), (e, v) -> (int) Y.compareAndExchange(this, e, v) == e);
            case "array" -> {
                int[] a = new int[1];
                yield cell(v -> (int) INTS.getAndSet(a, 0, v), (e, v) -> INTS.compareAndSet(a, 0, e, v));
            }
            case "heapView", "directView" -> {
                ByteBuffer b = kind.equals("heapView") ? ByteBuffer.allocate(16) : ByteBuffer.allocateDirect(16);
                int at = b.isDirect() ? b.alignmentOffset(0, 4) : 0; // JDK 25 refuses to say, of a heap buffer.
                yield cell(v -> (int) VIEW.getAndSet(b, at, v), (e, v) -> VIEW.compareAndSet(b, at, e, v));
            }
            case "unsafe" -> cell(v -> U.getAndSetInt(this, Y_AT, v), (e, v) -> U.compareAndSwapInt(this, Y_AT, e, v));
            default -> throw new IllegalArgumentException(kind);
        };
    }

    private static Cell cell(IntUnaryOperator getAndSet, Cas compareAndSet) {
        return new Cell() {
            @Override
            public int getAndSet(int v) {
                return getAndSet.applyAsInt(v);
            }

            @Override
            public boolean compareAndSet(int expected, int v) {
                return compareAndSet.apply(expected, v);
            }
        };
    }

    interface Cas {
        boolean apply(int expected, int v);
    }

    /**
     * One thread writes x, then 0 over the cell's 0; the other sets the cell from 0 to 1, then reads x. If the first saw 0
     * it came first, and the second read what it wrote: it must see x. Gives what each saw.
     */
    public static String publish(String kind) throws InterruptedException {
        SameValueWrites o = new SameValueWrites();
        Cell cell = o.cell(kind);
        int[] saw = new int[2];
        Thread a = new Thread(() -> {
            o.x = 1;
            saw[0] = cell.getAndSet(0);
        });
        Thread b = new Thread(() -> {
            cell.compareAndSet(0, 1);
            saw[1] = o.x;
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return saw[0] + " " + saw[1];
    }

    /** Equal to every other, and says if anything asks. */
    static final class Same {
        static int asked;

        @Override
        public boolean equals(Object other) {
            asked++;
            return other instanceof Same;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    /** An object swapped for one that equals it, after x is written: who sees the new one sees x. */
    public static String equalObjects() throws InterruptedException {
        SameValueWrites o = new SameValueWrites();
        Same first = new Same();
        AtomicReference<Same> ref = new AtomicReference<>(first);
        String[] saw = new String[1];
        Thread a = new Thread(() -> {
            o.x = 1;
            ref.compareAndSet(first, new Same());
        });
        Thread b = new Thread(() -> saw[0] = (ref.get() == first ? "old" : "new " + o.x));
        a.start();
        b.start();
        a.join();
        b.join();
        return saw[0] + ", equals called " + Same.asked;
    }
}

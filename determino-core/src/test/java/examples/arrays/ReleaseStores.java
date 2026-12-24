package examples.arrays;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicReference;
import org.agrona.UnsafeApi;

/**
 * Store buffering and message passing with the stores and loads made by each way Java has of a release, opaque or
 * volatile access short of a read-modify-write: VarHandles on fields, statics and elements, either {@code Unsafe} on
 * fields, statics and elements (one element, or a long in a {@code byte[]}), the atomics, their arrays and field
 * updaters. On x86 a release, ordered or opaque store is a plain {@code mov}: it waits in the store buffer, so with
 * such stores {@code sb} may end {@code 0 0} under TSO; a volatile store is followed by a locked instruction, so with
 * volatile stores it may not. {@code mp} with release stores and acquire loads never sees the flag without the data.
 */
public class ReleaseStores {
    static final sun.misc.Unsafe U;
    static final long INTS;
    static final long BYTES;
    static final long A8;
    static final long X;
    static final long Y;
    static final long SX;
    static final long SY;
    static final Object STATICS;

    static {
        try {
            Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            U = (sun.misc.Unsafe) f.get(null);
            INTS = U.arrayBaseOffset(int[].class);
            BYTES = U.arrayBaseOffset(byte[].class);
            A8 = BYTES + 8 + (8 - BYTES % 8) % 8;
            X = U.objectFieldOffset(Cell.class.getDeclaredField("x"));
            Y = U.objectFieldOffset(Cell.class.getDeclaredField("y"));
            Field sx = ReleaseStores.class.getDeclaredField("sx");
            SX = U.staticFieldOffset(sx);
            SY = U.staticFieldOffset(ReleaseStores.class.getDeclaredField("sy"));
            STATICS = U.staticFieldBase(sx);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static final String ONE = "1";
    static int sx;
    static int sy;

    static final class Cell {
        int x;
        int y;
        volatile int vx;
        volatile int vy;
    }

    static final VarHandle CX;
    static final VarHandle CY;
    static final VarHandle VX;
    static final VarHandle VY;
    static final VarHandle SXH;
    static final VarHandle SYH;
    static final VarHandle INT_ELEMENT = MethodHandles.arrayElementVarHandle(int[].class);
    static final AtomicIntegerFieldUpdater<Cell> UX = AtomicIntegerFieldUpdater.newUpdater(Cell.class, "vx");
    static final AtomicIntegerFieldUpdater<Cell> UY = AtomicIntegerFieldUpdater.newUpdater(Cell.class, "vy");

    static {
        try {
            MethodHandles.Lookup l = MethodHandles.lookup();
            CX = l.findVarHandle(Cell.class, "x", int.class);
            CY = l.findVarHandle(Cell.class, "y", int.class);
            VX = l.findVarHandle(Cell.class, "vx", int.class);
            VY = l.findVarHandle(Cell.class, "vy", int.class);
            SXH = l.findStaticVarHandle(ReleaseStores.class, "sx", int.class);
            SYH = l.findStaticVarHandle(ReleaseStores.class, "sy", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** The ways {@link #sb} may store and load: each a release, opaque or ordered store (x86: a plain mov). */
    public static final String[] BUFFERED = {"vhField", "vhFieldOpaque", "vhVolatileField", "vhStatic", "vhArray", "vhArrayOpaque", "sunField", "sunStatic",
        "internalField", "internalFieldOpaque", "internalStatic", "sunArray", "internalArray", "internalArrayOpaque", "wideOrdered", "wideRelease",
        "lazySet", "atomicRelease", "atomicOpaque", "atomicPlain", "atomicRef", "atomicArray", "atomicArrayRelease", "updater", "updaterRelease"};
    /** The ways with volatile stores (x86: a mov then a locked instruction). */
    public static final String[] DRAINED = {"volatileField", "vhVolatile", "vhArrayVolatile", "sunVolatile", "sunArrayVolatile", "wideVolatile",
        "atomicSet", "atomicArraySet", "updaterSet"};

    /**
     * One location each for x and y, of every kind: made by the class's initialiser, so that no store of the run's
     * own waits in a buffer before the threads start.
     */
    private static final class Locations {
        static final Cell cell = new Cell();
        static final int[] ints = new int[2];
        static final byte[] bytes = new byte[32];
        static final AtomicInteger ax = new AtomicInteger();
        static final AtomicInteger ay = new AtomicInteger();
        static final AtomicReference<String> rx = new AtomicReference<>("0");
        static final AtomicReference<String> ry = new AtomicReference<>("0");
        static final AtomicIntegerArray array = new AtomicIntegerArray(2);

        /** How a thread stores x (0) or y (1), chosen before any thread starts: no switch on a string between a store and a load. */
        static Storer storer(String how) {
            return switch (how) {
                case "vhField" -> which -> {
                    boolean x = which == 0;
                    (x ? CX : CY).setRelease(cell, 1);
                };
                case "vhFieldOpaque" -> which -> {
                    boolean x = which == 0;
                    (x ? CX : CY).setOpaque(cell, 1);
                };
                case "vhVolatileField" -> which -> {
                    boolean x = which == 0;
                    (x ? VX : VY).setRelease(cell, 1);
                };
                case "vhStatic" -> which -> {
                    boolean x = which == 0;
                    (x ? SXH : SYH).setRelease(1);
                };
                case "vhArray" -> which -> {
                    boolean x = which == 0;
                    INT_ELEMENT.setRelease(ints, which, 1);
                };
                case "vhArrayOpaque" -> which -> {
                    boolean x = which == 0;
                    INT_ELEMENT.setOpaque(ints, which, 1);
                };
                case "sunField" -> which -> {
                    boolean x = which == 0;
                    U.putOrderedInt(cell, x ? X : Y, 1);
                };
                case "sunStatic" -> which -> {
                    boolean x = which == 0;
                    U.putOrderedInt(STATICS, x ? SX : SY, 1);
                };
                case "internalField" -> which -> {
                    boolean x = which == 0;
                    UnsafeApi.putIntRelease(cell, x ? X : Y, 1);
                };
                case "internalFieldOpaque" -> which -> {
                    boolean x = which == 0;
                    UnsafeApi.putIntOpaque(cell, x ? X : Y, 1);
                };
                case "internalStatic" -> which -> {
                    boolean x = which == 0;
                    UnsafeApi.putIntRelease(STATICS, x ? SX : SY, 1);
                };
                case "sunArray" -> which -> {
                    boolean x = which == 0;
                    U.putOrderedInt(ints, INTS + 4L * which, 1);
                };
                case "internalArray" -> which -> {
                    boolean x = which == 0;
                    UnsafeApi.putIntRelease(ints, INTS + 4L * which, 1);
                };
                case "internalArrayOpaque" -> which -> {
                    boolean x = which == 0;
                    UnsafeApi.putIntOpaque(ints, INTS + 4L * which, 1);
                };
                case "wideOrdered" -> which -> {
                    boolean x = which == 0;
                    U.putOrderedLong(bytes, A8 + 8L * which, 1);
                };
                case "wideRelease" -> which -> {
                    boolean x = which == 0;
                    UnsafeApi.putLongRelease(bytes, A8 + 8L * which, 1);
                };
                case "lazySet" -> which -> {
                    boolean x = which == 0;
                    (x ? ax : ay).lazySet(1);
                };
                case "atomicRelease" -> which -> {
                    boolean x = which == 0;
                    (x ? ax : ay).setRelease(1);
                };
                case "atomicOpaque" -> which -> {
                    boolean x = which == 0;
                    (x ? ax : ay).setOpaque(1);
                };
                case "atomicPlain" -> which -> {
                    boolean x = which == 0;
                    (x ? ax : ay).setPlain(1);
                };
                case "atomicRef" -> which -> {
                    boolean x = which == 0;
                    (x ? rx : ry).lazySet(ONE);
                };
                case "atomicArray" -> which -> {
                    boolean x = which == 0;
                    array.lazySet(which, 1);
                };
                case "atomicArrayRelease" -> which -> {
                    boolean x = which == 0;
                    array.setRelease(which, 1);
                };
                case "updater" -> which -> {
                    boolean x = which == 0;
                    (x ? UX : UY).lazySet(cell, 1);
                };
                case "updaterRelease" -> which -> {
                    boolean x = which == 0;
                    (x ? VX : VY).setRelease(cell, 1);
                };
                case "volatileField" -> which -> {
                    boolean x = which == 0;
                    if (x) {
                        cell.vx = 1;
                    } else {
                        cell.vy = 1;
                    }
                };
                case "vhVolatile" -> which -> {
                    boolean x = which == 0;
                    (x ? CX : CY).setVolatile(cell, 1);
                };
                case "vhArrayVolatile" -> which -> {
                    boolean x = which == 0;
                    INT_ELEMENT.setVolatile(ints, which, 1);
                };
                case "sunVolatile" -> which -> {
                    boolean x = which == 0;
                    U.putIntVolatile(cell, x ? X : Y, 1);
                };
                case "sunArrayVolatile" -> which -> {
                    boolean x = which == 0;
                    U.putIntVolatile(ints, INTS + 4L * which, 1);
                };
                case "wideVolatile" -> which -> {
                    boolean x = which == 0;
                    U.putLongVolatile(bytes, A8 + 8L * which, 1);
                };
                case "atomicSet" -> which -> {
                    boolean x = which == 0;
                    (x ? ax : ay).set(1);
                };
                case "atomicArraySet" -> which -> {
                    boolean x = which == 0;
                    array.set(which, 1);
                };
                case "updaterSet" -> which -> {
                    boolean x = which == 0;
                    (x ? UX : UY).set(cell, 1);
                };
                default -> throw new IllegalArgumentException(how);
            };
        }

        static Loader loader(String how) {
            return switch (how) {
                case "vhField", "vhVolatile" -> which -> {
                    boolean x = which == 0;
                    return (int) (x ? CX : CY).getAcquire(cell);
                };
                case "vhFieldOpaque" -> which -> {
                    boolean x = which == 0;
                    return (int) (x ? CX : CY).getOpaque(cell);
                };
                case "vhVolatileField", "updaterRelease" -> which -> {
                    boolean x = which == 0;
                    return (int) (x ? VX : VY).getAcquire(cell);
                };
                case "volatileField" -> which -> {
                    boolean x = which == 0;
                    return x ? cell.vx : cell.vy;
                };
                case "vhStatic" -> which -> {
                    boolean x = which == 0;
                    return (int) (x ? SXH : SYH).getAcquire();
                };
                case "vhArray", "vhArrayVolatile" -> which -> {
                    boolean x = which == 0;
                    return (int) INT_ELEMENT.getAcquire(ints, which);
                };
                case "vhArrayOpaque" -> which -> {
                    boolean x = which == 0;
                    return (int) INT_ELEMENT.getOpaque(ints, which);
                };
                case "sunField", "sunVolatile" -> which -> {
                    boolean x = which == 0;
                    return U.getIntVolatile(cell, x ? X : Y);
                };
                case "sunStatic" -> which -> {
                    boolean x = which == 0;
                    return U.getIntVolatile(STATICS, x ? SX : SY);
                };
                case "internalField" -> which -> {
                    boolean x = which == 0;
                    return UnsafeApi.getIntAcquire(cell, x ? X : Y);
                };
                case "internalFieldOpaque" -> which -> {
                    boolean x = which == 0;
                    return UnsafeApi.getIntOpaque(cell, x ? X : Y);
                };
                case "internalStatic" -> which -> {
                    boolean x = which == 0;
                    return UnsafeApi.getIntAcquire(STATICS, x ? SX : SY);
                };
                case "sunArray", "sunArrayVolatile" -> which -> {
                    boolean x = which == 0;
                    return U.getIntVolatile(ints, INTS + 4L * which);
                };
                case "internalArray" -> which -> {
                    boolean x = which == 0;
                    return UnsafeApi.getIntAcquire(ints, INTS + 4L * which);
                };
                case "internalArrayOpaque" -> which -> {
                    boolean x = which == 0;
                    return UnsafeApi.getIntOpaque(ints, INTS + 4L * which);
                };
                case "wideOrdered", "wideVolatile" -> which -> {
                    boolean x = which == 0;
                    return U.getLongVolatile(bytes, A8 + 8L * which);
                };
                case "wideRelease" -> which -> {
                    boolean x = which == 0;
                    return UnsafeApi.getLongAcquire(bytes, A8 + 8L * which);
                };
                case "lazySet", "atomicSet" -> which -> {
                    boolean x = which == 0;
                    return (x ? ax : ay).get();
                };
                case "atomicRelease" -> which -> {
                    boolean x = which == 0;
                    return (x ? ax : ay).getAcquire();
                };
                case "atomicOpaque" -> which -> {
                    boolean x = which == 0;
                    return (x ? ax : ay).getOpaque();
                };
                case "atomicPlain" -> which -> {
                    boolean x = which == 0;
                    return (x ? ax : ay).getPlain();
                };
                case "atomicRef" -> which -> {
                    boolean x = which == 0;
                    return (x ? rx : ry).get() == ONE ? 1 : 0;
                };
                case "atomicArray", "atomicArraySet" -> which -> {
                    boolean x = which == 0;
                    return array.get(which);
                };
                case "atomicArrayRelease" -> which -> {
                    boolean x = which == 0;
                    return array.getAcquire(which);
                };
                case "updater", "updaterSet" -> which -> {
                    boolean x = which == 0;
                    return (x ? UX : UY).get(cell);
                };
                default -> throw new IllegalArgumentException(how);
            };
        }
    }

    /**
     * The program's own interfaces, not {@code java.util.function}'s: a call through one of the JDK's may be a view's
     * over the thread's arrays, which drains its buffered stores to them first.
     */
    interface Storer {
        void store(int which);
    }

    interface Loader {
        long load(int which);
    }

    private static void run(Runnable a, Runnable b) throws InterruptedException {
        Thread ta = new Thread(a);
        Thread tb = new Thread(b);
        ta.start();
        tb.start();
        ta.join();
        tb.join();
    }

    /** Store buffering: one thread stores x then loads y, the other stores y then loads x, each as {@code how} says. Prints "r1 r2". */
    public static String sb(String how) throws InterruptedException {
        Storer store = Locations.storer(how);
        Loader load = Locations.loader(how);
        long[] r = new long[2];
        run(() -> {
            store.store(0);
            r[0] = load.load(1);
        }, () -> {
            store.store(1);
            r[1] = load.load(0);
        });
        return r[0] + " " + r[1];
    }

    /** Store forwarding: one thread stores x and loads it back, while the other loads it. Prints "own other": own is always 1. */
    public static String forward(String how) throws InterruptedException {
        Storer store = Locations.storer(how);
        Loader load = Locations.loader(how);
        long[] r = new long[2];
        run(() -> {
            store.store(0);
            r[0] = load.load(0);
        }, () -> r[1] = load.load(0));
        return r[0] + " " + r[1];
    }

    /** Message passing: data then flag, each stored as {@code how} says; flag then data loaded likewise. Prints "flag data". */
    public static String mp(String how) throws InterruptedException {
        Storer store = Locations.storer(how);
        Loader load = Locations.loader(how);
        long[] r = new long[2];
        run(() -> {
            store.store(0);
            store.store(1);
        }, () -> {
            r[0] = load.load(1);
            r[1] = load.load(0);
        });
        return r[0] + " " + r[1];
    }
}

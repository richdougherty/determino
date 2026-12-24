package examples;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;

/**
 * One access to an array element or a field, made one way: an {@code Unsafe} or VarHandle call, plain or release.
 * The engine takes a different path for each depending on the memory model; the step is named for the call on every
 * path ({@code OpNamesTest}).
 */
public class OpNames {
    static final sun.misc.Unsafe U;
    static final long OBJECTS;
    static final long X;
    static final VarHandle ELEMENT = MethodHandles.arrayElementVarHandle(Object[].class);
    static final VarHandle CX;

    static final class Cell {
        int x;
        volatile int v;
    }

    static {
        try {
            Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            U = (sun.misc.Unsafe) f.get(null);
            OBJECTS = U.arrayBaseOffset(Object[].class);
            X = U.objectFieldOffset(Cell.class.getDeclaredField("x"));
            CX = MethodHandles.lookup().findVarHandle(Cell.class, "x", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static final AtomicIntegerFieldUpdater<Cell> V = AtomicIntegerFieldUpdater.newUpdater(Cell.class, "v");

    static final Object[] slots = new Object[1];
    static final Cell cell = new Cell();

    /** Makes the one access {@code how} names, on a thread of its own. */
    public static void access(String how) throws InterruptedException {
        Thread t = new Thread(() -> {
            switch (how) {
                case "unsafeElement" -> U.putObject(slots, OBJECTS, "a");
                case "unsafeElementRelease" -> U.putOrderedObject(slots, OBJECTS, "a");
                case "unsafeElementRead" -> U.getObject(slots, OBJECTS);
                case "vhElement" -> ELEMENT.set(slots, 0, "a");
                case "vhElementRelease" -> ELEMENT.setRelease(slots, 0, "a");
                case "unsafeField" -> U.putInt(cell, X, 1);
                case "vhField" -> CX.set(cell, 1);
                case "vhFieldRelease" -> CX.setRelease(cell, 1);
                case "updater" -> V.set(cell, 1);
                case "updaterLazy" -> V.lazySet(cell, 1);
                default -> throw new IllegalArgumentException(how);
            }
        });
        t.start();
        t.join();
    }
}

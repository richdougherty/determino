package examples.litmus;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReference;

/** As {@link ArrayIndexes}, where the element or its index isn't read by a plain array load or field load. */
public final class ElementIndexes {
    private ElementIndexes() {}

    private static final VarHandle INTS = MethodHandles.arrayElementVarHandle(int[].class);
    private static final VarHandle INDEX;

    static {
        try {
            INDEX = MethodHandles.lookup().findVarHandle(Shared.class, "index", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static final class Shared {
        final int[] data = {7, 0, 7, 7};
        final AtomicIntegerArray atomics = new AtomicIntegerArray(data);
        final AtomicInteger at = new AtomicInteger();
        int index;
        int seen;
        int read;
    }

    private interface Reader {
        void read(Shared s, int[] data, AtomicIntegerArray atomics);
    }

    private static String run(Reader reader) throws InterruptedException {
        Shared s = new Shared();
        int[] data = s.data;
        AtomicIntegerArray atomics = s.atomics;
        AtomicInteger at = s.at;
        Thread writer = new Thread(() -> {
            data[1] = 1;
            atomics.setPlain(1, 1);
            VarHandle.fullFence();
            s.index = 1;
            at.setPlain(1);
        });
        Thread other = new Thread(() -> reader.read(s, data, atomics));
        writer.start();
        other.start();
        writer.join();
        other.join();
        return s.seen + " " + s.read;
    }

    public static String atomicArray() throws InterruptedException {
        return run((s, data, atomics) -> {
            int i = s.index;
            int r = atomics.getPlain(i);
            s.seen = i;
            s.read = r;
        });
    }

    public static String atomicArrayOpaque() throws InterruptedException {
        return run((s, data, atomics) -> {
            int i = s.index;
            int r = atomics.getOpaque(i);
            s.seen = i;
            s.read = r;
        });
    }

    public static String handle() throws InterruptedException {
        return run((s, data, atomics) -> {
            int i = s.index;
            int r = (int) INTS.get(data, i);
            s.seen = i;
            s.read = r;
        });
    }

    public static String handleOpaque() throws InterruptedException {
        return run((s, data, atomics) -> {
            int i = s.index;
            int r = (int) INTS.getOpaque(data, i);
            s.seen = i;
            s.read = r;
        });
    }

    public static String indexByAHandle() throws InterruptedException {
        return run((s, data, atomics) -> {
            int i = (int) INDEX.get(s);
            int r = data[i];
            s.seen = i;
            s.read = r;
        });
    }

    public static String indexByAnAtomic() throws InterruptedException {
        return run((s, data, atomics) -> {
            AtomicInteger at = s.at;
            int i = at.getPlain();
            int r = data[i];
            s.seen = i;
            s.read = r;
        });
    }

    /** Two loads of one handle on one line are one site. */
    public static String twoOnALine() throws InterruptedException {
        return run((s, data, atomics) -> {
            int i = (int) INDEX.get(s), j = (int) INDEX.get(s);
            int r = data[i];
            s.seen = i;
            s.read = r;
        });
    }

    private static final class Box {
        int in;
    }

    private static final class Boxes {
        final Box box = new Box();
        final AtomicReference<Box> atomic = new AtomicReference<>();
        Box[] array = new Box[1];
        int seen;
        int read;
    }

    private interface BoxReader {
        Box read(Boxes b, AtomicReference<Box> atomic, Box[] array);
    }

    private static final VarHandle BOXES = MethodHandles.arrayElementVarHandle(Box[].class);

    private static String boxed(BoxReader reader) throws InterruptedException {
        Boxes b = new Boxes();
        Box box = b.box;
        AtomicReference<Box> atomic = b.atomic;
        Box[] array = b.array;
        Thread writer = new Thread(() -> {
            box.in = 1;
            VarHandle.fullFence();
            atomic.setPlain(box);
            array[0] = box;
        });
        Thread other = new Thread(() -> {
            Box got = reader.read(b, atomic, array);
            if (got != null) {
                b.seen = 1;
                b.read = got.in;
            }
        });
        writer.start();
        other.start();
        writer.join();
        other.join();
        return b.seen + " " + b.read;
    }

    /** The object itself by way of an atomic, or of a handle. */
    public static String objectInAnAtomic() throws InterruptedException {
        return boxed((b, atomic, array) -> atomic.getPlain());
    }

    public static String objectByAHandle() throws InterruptedException {
        return boxed((b, atomic, array) -> (Box) BOXES.get(array, 0));
    }

    /** Always the element that is written: its load may come before the index's. */
    public static String unrelated() throws InterruptedException {
        return run((s, data, atomics) -> {
            int i = (int) INDEX.get(s);
            int r = data[1];
            s.seen = i;
            s.read = r;
        });
    }
}

package examples.memory;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** An object reached again by another load, read by the same method: what it holds by then is there to see. */
public final class LoadedAnew {
    private LoadedAnew() {}

    private static final class Box {
        int x;

        int get() {
            return x;
        }
    }

    private static Box first, published;
    private static int after;
    private static final VarHandle PUBLISHED, ELEMENT = MethodHandles.arrayElementVarHandle(Box[].class);

    static {
        try {
            PUBLISHED = MethodHandles.lookup().findStaticVarHandle(LoadedAnew.class, "published", Box.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** The box is read, changed, published, and read through that. If it was found published, the second read is 1. */
    public static String field() throws InterruptedException {
        Box b = new Box();
        first = b;
        published = null;
        Thread t = new Thread(() -> {
            b.x = 1;
            PUBLISHED.setRelease(b);
        });
        t.start();
        int one = first.get();
        Box p = published;
        int two = p == null ? -1 : p.get();
        t.join();
        return one + " " + two;
    }

    private static final AtomicReference<Box> REFERENCE = new AtomicReference<>();
    private static final AtomicReferenceArray<Box> REFERENCES = new AtomicReferenceArray<>(1);

    /** The same, published in an {@code AtomicReference} and read by {@code getPlain}. */
    public static String atomicReference() throws InterruptedException {
        Box b = new Box();
        first = b;
        Thread t = new Thread(() -> {
            b.x = 1;
            REFERENCE.setRelease(b);
        });
        t.start();
        int one = first.get();
        Box p = REFERENCE.getPlain();
        int two = p == null ? -1 : p.get();
        t.join();
        return one + " " + two;
    }

    /** The same, in an {@code AtomicReferenceArray}. */
    public static String atomicReferenceArray() throws InterruptedException {
        Box b = new Box();
        first = b;
        Thread t = new Thread(() -> {
            b.x = 1;
            REFERENCES.setRelease(0, b);
        });
        t.start();
        int one = first.get();
        Box p = REFERENCES.getPlain(0);
        int two = p == null ? -1 : p.get();
        t.join();
        return one + " " + two;
    }

    /** The same, published in an array. */
    public static String element() throws InterruptedException {
        Box b = new Box();
        first = b;
        Box[] in = new Box[1];
        Thread t = new Thread(() -> {
            b.x = 1;
            ELEMENT.setRelease(in, 0, b);
        });
        t.start();
        int one = first.get();
        Box p = in[0];
        int two = p == null ? -1 : p.get();
        t.join();
        return one + " " + two;
    }

    /** A loop that reads through one field each time round: both loads may be made once, before it. */
    public static String loop() throws InterruptedException {
        Box b = new Box();
        first = b;
        after = 0;
        Thread t = new Thread(() -> {
            b.x = 1;
            after = 1;
        });
        t.start();
        StringBuilder seen = new StringBuilder();
        for (int i = 0; i < 2; i++) {
            seen.append(first.get()).append(' ').append(after).append(i == 0 ? " then " : "");
        }
        t.join();
        return seen.toString();
    }

    /** The same through an element. */
    public static String loopThroughAnElement() throws InterruptedException {
        Box b = new Box();
        Box[] in = {b};
        after = 0;
        Thread t = new Thread(() -> {
            b.x = 1;
            after = 1;
        });
        t.start();
        StringBuilder seen = new StringBuilder();
        for (int i = 0; i < 2; i++) {
            seen.append(in[0].get()).append(' ').append(after).append(i == 0 ? " then " : "");
        }
        t.join();
        return seen.toString();
    }

    /** One load of an element, of {@code arrays} arrays one after another. */
    public static String manyArrays(String arrays) {
        Box[] all = {new Box()};
        Box one = all[0];
        int same = 0;
        for (int i = 0; i < Integer.parseInt(arrays); i++) {
            Box[] copy = all.clone();
            if (copy[0] == one) {
                same++;
            }
        }
        return "" + same;
    }
}

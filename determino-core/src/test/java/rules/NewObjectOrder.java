package rules;

import java.lang.invoke.VarHandle;

/** A store and a `new`: the reader sees the object, and then whether it sees the store. */
public class NewObjectOrder {
    static final class Box {
        int v;

        Box(int v) {
            this.v = v;
        }
    }

    static final class State {
        int x, y;
        Box box;
        Object object;
        int[] array;
        Object[] in = new Object[1];
        String seen;
    }

    static Object made;

    private static String run(State s, Runnable writes, java.util.function.BooleanSupplier found) throws InterruptedException {
        Thread writer = new Thread(writes);
        Thread reader = new Thread(() -> {
            boolean there = found.getAsBoolean();
            VarHandle.acquireFence();
            s.seen = there + " " + s.x;
        });
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        return s.seen;
    }

    public static String object() throws InterruptedException {
        State s = new State();
        return run(s, () -> {
            s.x = 1;
            s.object = new Object();
        }, () -> s.object != null);
    }

    public static String box() throws InterruptedException {
        State s = new State();
        return run(s, () -> {
            s.x = 1;
            s.box = new Box(1);
        }, () -> s.box != null);
    }

    public static String array() throws InterruptedException {
        State s = new State();
        return run(s, () -> {
            s.x = 1;
            s.array = new int[1];
        }, () -> s.array != null);
    }

    public static String inAStatic() throws InterruptedException {
        State s = new State();
        return run(s, () -> {
            s.x = 1;
            made = new Object();
        }, () -> made != null);
    }

    public static String inAnArray() throws InterruptedException {
        State s = new State();
        return run(s, () -> {
            s.x = 1;
            s.in[0] = new Object();
        }, () -> s.in[0] != null);
    }

    public static String byALocal() throws InterruptedException {
        State s = new State();
        return run(s, () -> {
            s.x = 1;
            Object o = new Object();
            s.object = o;
        }, () -> s.object != null);
    }

    public static String oneOfTwo() throws InterruptedException {
        State s = new State();
        return run(s, () -> {
            s.x = 1;
            s.object = s.y == 0 ? new Object() : new Box(1);
        }, () -> s.object != null);
    }

    /** What it is stored in is a new object too on the other path, not on this. */
    public static String inWhatMayBeNew() throws InterruptedException {
        State s = new State();
        return run(s, () -> put(s, s), () -> s.object != null);
    }

    private static void put(State s, State to) {
        if (to == null) {
            to = new State();
        }
        s.x = 1;
        to.object = new Object();
    }

    /** The store comes after the `new`. */
    public static String storeAfterTheNew() throws InterruptedException {
        State s = new State();
        return run(s, () -> {
            Box b = new Box(1);
            s.x = 1;
            s.box = b;
        }, () -> s.box != null);
    }

    /** The object never leaves the method, so C2 doesn't make it: x and y are two plain stores. */
    public static String objectThatStays() throws InterruptedException {
        State s = new State();
        return run(s, () -> {
            s.x = 1;
            Box b = new Box(1);
            s.y = b.v;
        }, () -> s.y != 0);
    }

    /** C2 would keep this order; we don't see here that the object leaves. */
    public static String madeByACall() throws InterruptedException {
        State s = new State();
        return run(s, () -> {
            s.x = 1;
            s.object = make();
        }, () -> s.object != null);
    }

    private static Object make() {
        return new Object();
    }
}

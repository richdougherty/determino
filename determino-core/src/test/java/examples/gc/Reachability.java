package examples.gc;

import java.lang.ref.SoftReference;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Reachability the precise collector must get right, from a review: values held by fields the
 * memory model never models (strings, boxes, JDK collections), references reachable only through
 * other references, loops under LAST_USE, finalizers on reachable objects, monitors, and values
 * held only on the operand stack. Each returns "kept" (or the like) when the collector is right.
 */
public final class Reachability {
    private Reachability() {}

    static final class Box { int v; Box(int v) { this.v = v; } }
    static final class Holder { Object f; }
    static final class Num extends Number {
        Object payload;
        public int intValue() { return 0; } public long longValue() { return 0; }
        public float floatValue() { return 0; } public double doubleValue() { return 0; }
    }

    /**
     * LAST_USE: a local read inside a loop is live until the last iteration's read, not the
     * first's (the last read in the bytecode is inside the loop, and runs three times).
     */
    public static String loop() {
        Box o = new Box(1);
        WeakReference<Box> w = new WeakReference<>(o);
        String res = "kept";
        for (int i = 0; i < 3; i++) {
            Heap.sink(o.v);
            System.gc();
            if (w.get() == null && res.equals("kept")) {
                res = "cleared at iter " + i;
            }
        }
        return res;
    }

    static Holder holder;

    /** A String held strongly by a field: a weak reference to it must not clear. */
    public static String stringField() {
        holder = new Holder();
        holder.f = new String("key");
        WeakReference<Object> w = new WeakReference<>(holder.f);
        System.gc();
        return w.get() == null ? "cleared though strongly held" : "kept";
    }

    /** A guest Number subclass held by a field, and what it holds. */
    public static String numberField() {
        holder = new Holder();
        Num n = new Num();
        n.payload = new Box(2);
        holder.f = n;
        WeakReference<Object> w1 = new WeakReference<>(n);
        WeakReference<Object> w2 = new WeakReference<>(n.payload);
        n = null;
        System.gc();
        return (w1.get() == null ? "num cleared" : "num kept") + ", " + (w2.get() == null ? "payload cleared" : "payload kept");
    }

    static SoftReference<WeakReference<Box>> soft;
    static Box strong;

    /** A WeakReference reachable only through a soft referent stops being tracked. */
    public static String weakInsideSoft() {
        strong = new Box(3);
        soft = new SoftReference<>(new WeakReference<>(strong));
        System.gc();          // weak ref object is only softly reachable here
        strong = null;        // now the Box is only weakly reachable
        System.gc();
        System.gc();
        WeakReference<Box> w = soft.get();
        if (w == null) return "soft cleared";
        return w.get() == null ? "weak cleared" : "weak never cleared";
    }

    /** An ArrayList (real JDK) holding a guest object. */
    public static String arrayList() {
        List<Object> l = new ArrayList<>();
        l.add(new Box(4));
        WeakReference<Object> w = new WeakReference<>(l.get(0));
        System.gc();
        return (w.get() == null ? "cleared" : "kept") + " size " + l.size();
    }

    static int finalized;
    static final class Fin {
        @Override protected void finalize() { finalized++; }
    }
    static List<Object> list;
    /** A finalizable object held only by an ArrayList: finalized while reachable, then again after re-registration. */
    public static String finInList() {
        list = new ArrayList<>();
        list.add(new Fin());
        for (int i = 0; i < 3; i++) {
            System.gc();
            System.runFinalization();
            Object o = list.get(0);
            o = null;
        }
        return "finalized " + finalized + " times while reachable";
    }

    static WeakReference<Object> self;
    static final class Locked {
        synchronized String run() {
            self = new WeakReference<>(this);
            System.gc();
            return self.get() == null ? "monitor owner cleared while locked" : "kept";
        }
    }
    public static String syncMethod() {
        return new Locked().run();
    }
    public static String syncBlock() {
        Object lock = new Object();
        WeakReference<Object> w = new WeakReference<>(lock);
        synchronized (lock) {
            System.gc();
            return w.get() == null ? "monitor cleared while held" : "kept";
        }
    }

    public static String monitorTemps() {
        Box first = new Box(0);
        WeakReference<Box> w = new WeakReference<>(first);
        first = null;
        Box o = w.get();
        for (int i = 0; i < 1000; i++) {
            synchronized (o) { o.v++; }
            o = new Box(i);
        }
        o = null;
        System.gc();
        return w.get() == null ? "cleared" : "kept by a finished synchronized block's pin";
    }

    static final class Pair { final Object a, b; Pair(Object a, Object b) { this.a = a; this.b = b; } }
    static Pair kept;
    public static String operandStack() {
        kept = new Pair(new Fin(), new Box(1));
        System.gc();
        System.runFinalization();
        return "finalized " + finalized + " while reachable from a static";
    }

    static Object forceGc() {
        System.gc();
        return null;
    }

    static String check(Object x, java.lang.ref.WeakReference<Object> w, Object ignored) {
        return w.get() == x ? "kept" : "cleared while on the stack";
    }

    /** A local at its last use, still on the operand stack while a later argument collects. */
    public static String lastUseOnTheStack() {
        Object x = new Object();
        java.lang.ref.WeakReference<Object> w = new java.lang.ref.WeakReference<>(x);
        return check(x, w, forceGc());
    }

    static Object field;

    /** A field's value on the operand stack while a later argument clears the field and collects. */
    public static String fieldOnTheStack() {
        field = new Object();
        java.lang.ref.WeakReference<Object> w = new java.lang.ref.WeakReference<>(field);
        return check(field, w, clearAndGc());
    }

    static Object clearAndGc() {
        field = null;
        System.gc();
        return null;
    }
}

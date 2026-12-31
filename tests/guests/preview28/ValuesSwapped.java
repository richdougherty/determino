import java.io.*;
import java.lang.invoke.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Values in fields that change atomically, in collections for many threads, written and read again. */
public class ValuesSwapped {
    value record Point(int x, int y) implements Serializable {}
    Object any = new Point(1, 2);
    volatile Point point = new Point(1, 2);
    static final VarHandle ANY, POINT, ROW;
    static {
        try {
            ANY = MethodHandles.lookup().findVarHandle(ValuesSwapped.class, "any", Object.class);
            POINT = MethodHandles.lookup().findVarHandle(ValuesSwapped.class, "point", Point.class);
            ROW = MethodHandles.arrayElementVarHandle(Point[].class);
        } catch (Exception e) { throw new Error(e); }
    }
    interface Does { Object it() throws Throwable; }
    static void say(String what, Does d) {
        Object o;
        try { o = d.it(); } catch (Throwable t) { o = t; }
        System.out.println(what + ": " + o);
    }
    public static void main(String[] args) {
        ValuesSwapped a = new ValuesSwapped();
        say("reference", () -> { var r = new AtomicReference<Object>(new Point(1, 2)); return r.compareAndSet(new Point(1, 2), new Point(3, 4)) + " " + r + " " + r.compareAndSet(new Point(1, 2), null); });
        say("a number", () -> { var r = new AtomicReference<Integer>(1000); return r.compareAndSet(1000, 2000) + " " + r + " " + r.compareAndExchange(2000, 3000) + " " + r; });
        say("handle", () -> ANY.compareAndSet(a, (Object) new Point(1, 2), (Object) "b") + " " + a.any);
        say("typed handle", () -> POINT.compareAndSet(a, new Point(1, 2), new Point(5, 6)) + " " + POINT.compareAndSet(a, new Point(1, 2), new Point(7, 8)) + " " + a.point);
        say("exchange", () -> POINT.compareAndExchange(a, new Point(5, 6), new Point(7, 8)) + " " + POINT.getAndSet(a, new Point(9, 9)) + " " + a.point);
        say("weak", () -> { while (!POINT.weakCompareAndSetPlain(a, new Point(9, 9), new Point(0, 0))) {} return a.point; });
        say("elements", () -> { Point[] row = { new Point(1, 1), null }; return ROW.compareAndSet(row, 0, new Point(1, 1), new Point(2, 2)) + " " + ROW.compareAndSet(row, 1, null, new Point(3, 3)) + " " + Arrays.toString(row); });
        say("updater", () -> { var u = AtomicReferenceFieldUpdater.newUpdater(ValuesSwapped.class, Point.class, "point"); return u.compareAndSet(a, new Point(0, 0), new Point(1, 0)) + " " + a.point; });
        say("array of references", () -> { var r = new AtomicReferenceArray<Integer>(new Integer[] { 500, 600 }); return r.compareAndSet(1, 600, 700) + " " + r; });
        say("map", () -> { var m = new ConcurrentHashMap<Point, Integer>(); for (int i = 0; i < 100; i++) m.merge(new Point(i % 3, 0), i, Integer::sum); return new TreeMap<>(Map.of("a", m.get(new Point(1, 0)))) + " " + m.replace(new Point(2, 0), m.get(new Point(2, 0)), 1234) + " " + m.remove(new Point(2, 0), 1234); });
        say("queue", () -> { var q = new LinkedBlockingQueue<Integer>(List.of(1000, 2000)); return q.remove(2000) + " " + q; });
        say("stamped", () -> { var r = new AtomicStampedReference<Integer>(1000, 1); return r.compareAndSet(1000, 2000, 1, 2) + " " + r.getReference(); });
        say("written and read", () -> { var out = new ByteArrayOutputStream(); try (var o = new ObjectOutputStream(out)) { o.writeObject(new Point(4, 5)); o.writeObject(77777); o.writeObject(Optional.of(1).get()); }
            var in = new ObjectInputStream(new ByteArrayInputStream(out.toByteArray())); return (in.readObject() == (Object) new Point(4, 5)) + " " + (in.readObject() == (Object) 77777); });
        say("proxied", () -> { var p = (Comparable<?>) java.lang.reflect.Proxy.newProxyInstance(ValuesSwapped.class.getClassLoader(), new Class<?>[] { Comparable.class }, (q, m, x) -> 1); return p.getClass().isValue(); });
        say("method handle", () -> MethodHandles.lookup().findConstructor(Point.class, MethodType.methodType(void.class, int.class, int.class)).invoke(1, 2));
        say("scoped", () -> { var v = ScopedValue.<Point>newInstance(); return ScopedValue.where(v, new Point(6, 7)).call(() -> v.get()); });
        say("thread local", () -> { var t = ThreadLocal.withInitial(() -> new Point(8, 9)); return t.get(); });
        say("string", () -> "" + new Point(1, 2) + 5000 + Optional.of(3));
    }
}

import java.lang.invoke.MethodHandles;
import java.lang.ref.WeakReference;
import java.lang.reflect.*;
import java.time.*;
import java.util.*;
import java.util.stream.*;

/** Value classes, as JDK 28 has them with previews: what tells two of their objects apart, and what they refuse. */
public class Values {
    value record Point(int x, int y) {}
    value record Line(Point from, Point to) {}
    value record Mixed(byte b, short s, char c, boolean z, int i, long l, float f, double d, String text) {}
    static abstract value class Shape { abstract int size(); }
    static value class Square extends Shape {
        final int side;
        Square(int side) { this.side = side; }
        int size() { return side * side; }
    }
    static value class Empty {}
    /** Its fields are set on two ways, before the constructor above is called. */
    static value class Ordered {
        final int low, high;
        Ordered(int a, int b) {
            if (a < b) { low = a; high = b; } else { low = b; high = a; }
            super();
        }
        public String toString() { return low + ".." + high; }
    }
    static class Plain { final int x = 1; }
    static value class Tagged<T extends Comparable<T>> implements Comparable<Tagged<T>> {
        final T of;
        Tagged(T of) { this.of = of; }
        public int compareTo(Tagged<T> o) { return of.compareTo(o.of); }
        public String toString() { return "<" + of + ">"; }
    }

    interface Does { Object it() throws Throwable; }
    static void say(String what, Does d) {
        Object o;
        try { o = d.it(); } catch (InvocationTargetException e) { o = "in it " + e.getCause(); } catch (Throwable t) { o = t; }
        System.out.println(what + ": " + o);
    }
    static boolean same(Object a, Object b) { return a == b; }

    public static void main(String[] args) throws Throwable {
        say("points", () -> same(new Point(1, 2), new Point(1, 2)) + " " + same(new Point(1, 2), new Point(2, 1)));
        say("not the same", () -> new Point(1, 2) != new Point(1, 2));
        say("lines", () -> same(new Line(new Point(1, 2), null), new Line(new Point(1, 2), null)));
        String one = new String("t"), other = new String("t");
        say("by what a reference is", () -> same(mixed(0f, one), mixed(0f, one)) + " " + same(mixed(0f, one), mixed(0f, other)));
        say("equals", () -> mixed(0f, one).equals(mixed(0f, other)));
        say("zeros", () -> same(mixed(0f, one), mixed(-0f, one)));
        say("two that are not numbers", () -> same(mixed(Float.NaN, one), mixed(Float.intBitsToFloat(0x7fc00001), one)));
        say("another class", () -> same(new Point(1, 1), new Square(1)) + " " + same(new Empty(), new Empty()));
        say("null", () -> same(new Point(1, 1), null) + " " + same(null, null));
        say("numbers", () -> same(Integer.valueOf(1234), Integer.valueOf(1234)) + " " + same(1234L, 1234L) + " " + same(1234, 1234L));
        say("doubles", () -> same(0.5, 0.5) + " " + same(0.0, -0.0) + " " + same(Double.NaN, Double.NaN));
        say("times", () -> same(LocalDate.of(2026, 12, 31), LocalDate.parse("2026-12-31")) + " " + same(Duration.ofSeconds(5), Duration.ofSeconds(5)));
        say("optionals", () -> same(Optional.of("a"), Optional.of("a")) + " " + same(OptionalInt.of(7), OptionalInt.of(7)));
        say("texts", () -> same(one, other));
        say("hashes", () -> (System.identityHashCode(new Point(1, 2)) == System.identityHashCode(new Point(1, 2)))
            + " " + (new Square(3).hashCode() == new Square(3).hashCode()) + " " + (System.identityHashCode(new Point(1, 2)) == System.identityHashCode(new Point(2, 2))));
        say("ordered", () -> new Ordered(5, 3) + " " + new Ordered(3, 5) + " " + same(new Ordered(5, 3), new Ordered(3, 5)));

        for (Object o : new Object[] { new Point(1, 2), 5, Optional.empty(), LocalDate.EPOCH, new Empty() }) {
            say("synchronized", () -> { synchronized (o) { return "in"; } });
        }
        say("synchronized on null", () -> { synchronized ((Object) null) { return "in"; } });
        say("wait", () -> { ((Object) new Point(1, 2)).wait(1); return "waited"; });
        say("notify", () -> { ((Object) new Point(1, 2)).notify(); return "notified"; });
        say("holds", () -> Thread.holdsLock(new Point(1, 2)));
        say("weak", () -> new WeakReference<Object>(new Point(1, 2)));
        say("weak of a number", () -> new WeakReference<Object>(5));
        say("weak map", () -> new WeakHashMap<Object, String>().put(new Point(1, 2), "a"));
        say("cleaner", () -> java.lang.ref.Cleaner.create().register(new Point(1, 2), () -> {}));
        say("required", () -> Objects.requireIdentity(new Point(1, 2)));

        for (Class<?> c : new Class<?>[] { Point.class, Shape.class, Square.class, Integer.class, Number.class, Record.class, Object.class, String.class,
                Values.class, Plain.class, Does.class, Point[].class, int[].class, int.class, Optional.class, Runnable.class, Thread.State.class }) {
            say(c.getName(), () -> c.isValue() + " " + Integer.toHexString(c.getModifiers()) + " [" + Modifier.toString(c.getModifiers()) + "] " + c.accessFlags());
        }
        Runnable lambda = () -> {};
        say("a lambda", () -> lambda.getClass().isValue() + " " + Objects.hasIdentity(lambda) + " " + Objects.hasIdentity(new int[1]) + " " + Objects.hasIdentity(5));
        say("fields", () -> Stream.of(Square.class.getDeclaredFields()).map(f -> f + " " + f.accessFlags()).toList());
        say("a field of one that isn't", () -> Stream.of(Plain.class.getDeclaredFields()).map(f -> f + " " + f.accessFlags()).toList());
        say("set by reflection", () -> { Field f = Square.class.getDeclaredField("side"); f.setAccessible(true); Object o = new Square(2); f.set(o, 3); return ((Square) o).side; });
        say("read by reflection", () -> { Field f = Square.class.getDeclaredField("side"); f.setAccessible(true); return f.get(new Square(2)); });
        say("read by a handle", () -> (int) MethodHandles.lookup().findVarHandle(Square.class, "side", int.class).get(new Square(4)));
        say("made by reflection", () -> Square.class.getDeclaredConstructor(int.class).newInstance(4).size());

        Point[] row = new Point[4];
        say("elements", () -> { Arrays.setAll(row, i -> new Point(i, i)); row[2] = null; return Arrays.toString(row) + " " + same(row[1], new Point(1, 1)); });
        say("copies", () -> Arrays.toString(Arrays.copyOf(row, 5)) + " " + Arrays.toString(row.clone()) + " " + Arrays.asList(row).indexOf(new Point(3, 3)));
        say("a wrong element", () -> { Object[] o = row; o[0] = "a"; return "stored"; });
        say("lists", () -> IntStream.range(0, 6).mapToObj(i -> new Tagged<>((i * 5) % 6)).sorted().map(Object::toString).collect(Collectors.joining()));
        Map<Object, String> byIdentity = new IdentityHashMap<>();
        say("map by identity", () -> { byIdentity.put(new Point(1, 2), "a"); byIdentity.put(new Point(1, 2), "b"); byIdentity.put(5000, "c"); return byIdentity.get(new Point(1, 2)) + byIdentity.get(5000) + byIdentity.size(); });
        say("map", () -> { var m = new HashMap<Object, Integer>(); for (int i = 0; i < 1000; i++) m.merge(new Point(i % 10, i % 5), 1, Integer::sum); return m.size() + " " + m.get(new Point(7, 2)); });
        say("pattern", () -> new Line(new Point(1, 2), new Point(3, 4)) instanceof Line(Point(int a, _), Point(_, int b)) ? a + b : 0);
        say("switch", () -> { Object o = new Square(3); return switch (o) { case Point p -> "point"; case Shape s when s.size() > 5 -> "large"; default -> "other"; }; });
        int[] sum = new int[1];
        for (int i = 0; i < 20_000; i++) { Point a = new Point(i, 1), b = new Point(i, i & 1); if (a == b) sum[0]++; }
        say("in a loop", () -> sum[0]);
        say("in another thread", () -> { var q = new java.util.concurrent.SynchronousQueue<Point>(); Thread.ofVirtual().start(() -> { try { q.put(new Point(8, 9)); } catch (InterruptedException e) { } }); return same(q.take(), new Point(8, 9)); });
    }

    static Mixed mixed(float f, String text) { return new Mixed((byte) 1, (short) 2, 'c', true, 4, 5, f, 6, text); }
}

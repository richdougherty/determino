import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import jdk.internal.vm.annotation.NullRestricted;

/** Fields that can't hold null: what is refused, and in which words. */
public class NoNulls {
    static value class Point {
        int x, y;

        Point(int x, int y) {
            this.x = x;
            this.y = y;
        }
    }

    static class Holder {
        @NullRestricted Point point;
        Point plain;
        @NullRestricted String text;

        Holder() {
            point = new Point(1, 2);
            text = "t";
            super();
        }
    }

    static value class Pair {
        @NullRestricted Point first;
        Point second;

        Pair(Point first, Point second) {
            this.first = first;
            this.second = second;
        }
    }

    static void tries(String what, Runnable r) {
        try {
            r.run();
            System.out.println(what + ": done");
        } catch (Throwable e) {
            System.out.println(what + ": " + e);
        }
    }

    public static void main(String[] args) throws Throwable {
        for (int round = 0; round < 2; round++) {
            System.out.println("round " + round);
            round(args);
        }
    }

    static void round(String[] args) throws Throwable {
        Holder h = new Holder();
        Point none = args.length > 5 ? new Point(0, 0) : null;
        tries("store", () -> h.point = none);
        tries("store to plain", () -> h.plain = none);
        tries("store to text", () -> h.text = null);
        Holder absent = args.length > 5 ? h : null;
        tries("store to no object", () -> absent.point = new Point(3, 4));
        tries("null to no object", () -> absent.point = none);
        tries("pair", () -> new Pair(none, none));
        tries("pair of one", () -> System.out.println(new Pair(new Point(5, 6), none).second));
        Field f = Holder.class.getDeclaredField("point");
        tries("reflection", () -> {
            try {
                f.set(h, null);
            } catch (IllegalAccessException e) {
                throw new AssertionError(e);
            }
        });
        VarHandle v = MethodHandles.lookup().findVarHandle(Holder.class, "point", Point.class);
        tries("handle", () -> v.set(h, none));
        tries("swap", () -> System.out.println(v.compareAndSet(h, h.point, none)));
        tries("swap of the same", () -> System.out.println(v.compareAndSet(h, new Point(1, 2), new Point(7, 8))));
        MethodHandle setter = MethodHandles.lookup().findSetter(Holder.class, "point", Point.class);
        tries("setter", () -> {
            try {
                setter.invoke(h, none);
            } catch (Throwable e) {
                if (e instanceof RuntimeException r) {
                    throw r;
                }
                throw new AssertionError(e);
            }
        });
        System.out.println(h.point.x + " " + h.point.y + " " + h.plain + " " + h.text);
        System.out.println(f.toGenericString() + " " + f.getModifiers() + " " + f.accessFlags());
        for (String n : new String[] {"text", "plain"}) {
            Field g = Holder.class.getDeclaredField(n);
            System.out.println(g.toGenericString() + " " + g.getModifiers() + " " + g.accessFlags());
        }
    }
}

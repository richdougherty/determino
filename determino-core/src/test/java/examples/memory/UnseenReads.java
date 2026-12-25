package examples.memory;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;

/** Copies made by code nobody sees inside ({@code clone}, {@code Arrays.copyOf}), against another thread's writes. */
public class UnseenReads {
    static class Point {
        int v;
    }

    static class Box implements Cloneable {
        int x;
        Point ref;

        Box copy() {
            try {
                return (Box) super.clone();
            } catch (CloneNotSupportedException e) {
                throw new AssertionError(e);
            }
        }
    }

    static class Holder implements Cloneable {
        final Point point;

        Holder(Point point) {
            this.point = point;
        }

        Holder copy() {
            try {
                return (Holder) super.clone();
            } catch (CloneNotSupportedException e) {
                throw new AssertionError(e);
            }
        }
    }

    private static final VarHandle REF;

    static {
        try {
            REF = MethodHandles.lookup().findVarHandle(Box.class, "ref", Point.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static void run(Runnable writer, Runnable reader) throws InterruptedException {
        Thread w = new Thread(writer);
        Thread r = new Thread(reader);
        w.start();
        r.start();
        w.join();
        r.join();
    }

    private static Point made() {
        Point p = new Point();
        p.v = 1;
        return p;
    }

    /** What the copy has of a field, then a read of the field itself. */
    public static String cloneThenField() throws InterruptedException {
        Box b = new Box();
        int[] seen = new int[2];
        run(() -> b.x = 1, () -> {
            Box c = b.copy();
            seen[0] = c.x;
            seen[1] = b.x;
        });
        return seen[0] + " " + seen[1];
    }

    public static String arrayCloneThenElement() throws InterruptedException {
        int[] a = new int[1];
        int[] seen = new int[2];
        run(() -> a[0] = 1, () -> {
            int[] c = a.clone();
            seen[0] = c[0];
            seen[1] = a[0];
        });
        return seen[0] + " " + seen[1];
    }

    public static String hashThenElement() throws InterruptedException {
        int[] a = new int[1];
        int[] seen = new int[2];
        run(() -> a[0] = 1, () -> {
            seen[0] = Arrays.hashCode(a) - 31;
            seen[1] = a[0];
        });
        return seen[0] + " " + seen[1];
    }

    /** A point published by a release write, reached by the reference in a copy: its v, or -1 for no point yet. */
    public static String cloneThenPoint() throws InterruptedException {
        Box b = new Box();
        int[] seen = {-1};
        run(() -> REF.setRelease(b, made()), () -> {
            Point p = b.copy().ref;
            if (p != null) {
                seen[0] = p.v;
            }
        });
        return "" + seen[0];
    }

    public static String copyOfThenPoint() throws InterruptedException {
        Point[] a = new Point[1];
        int[] seen = {-1};
        run(
                () -> {
                    Point p = made();
                    VarHandle.releaseFence();
                    a[0] = p;
                },
                () -> {
                    Point p = Arrays.copyOf(a, 1)[0];
                    if (p != null) {
                        seen[0] = p.v;
                    }
                });
        return "" + seen[0];
    }

    /** The point is in a final field, so that any reference to its holder will do. */
    public static String cloneThenFinalPoint() throws InterruptedException {
        Holder[] a = new Holder[1];
        int[] seen = {-1};
        run(() -> a[0] = new Holder(made()), () -> {
            Holder h = a[0];
            if (h != null) {
                seen[0] = h.copy().point.v;
            }
        });
        return "" + seen[0];
    }

    static class Two implements Cloneable {
        int x;
        int y;

        Two copy() {
            try {
                return (Two) super.clone();
            } catch (CloneNotSupportedException e) {
                throw new AssertionError(e);
            }
        }
    }

    /** What the copy has of the field written last, then a read of the one written first. */
    public static String cloneThenAnotherField() throws InterruptedException {
        Two b = new Two();
        int[] seen = new int[2];
        run(() -> {
            b.y = 1;
            b.x = 1;
        }, () -> {
            Two c = b.copy();
            seen[0] = c.x;
            seen[1] = b.y;
        });
        return seen[0] + " " + seen[1];
    }
}

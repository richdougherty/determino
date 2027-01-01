import java.util.ArrayList;
import java.util.List;

/** The program that {@link Drive} debugs: a little of everything that a debugger can ask for. */
public class Driven {
    interface Shape {
        double area();
        default String name() { return "shape"; }
    }

    static class Square implements Shape {
        final int side;
        String label;
        Square(int side, String label) {
            this.side = side;
            this.label = label;
        }
        public double area() { return side * side; }
        int grown(int by) { return side + by; }
        static int twice(int n) { return 2 * n; }
        void fails(String why) { throw new IllegalStateException(why); }
    }

    static int count;
    static long total = 1L << 40;
    static String text = "begin";
    static final Object LOCK = new Object();
    static final int[] NUMBERS = {3, 1, 2};
    static final List<Square> SQUARES = new ArrayList<>();

    static int adds(int a, int b) {
        int sum = a + b;
        count = sum;
        return sum;
    }

    static void counts(int times) {
        for (int i = 0; i < times; i++) {
            total += i;
        }
    }

    static void primitives(boolean z, byte b, char c, short s, int i, long j, float f, double d) {
        String all = "" + z + b + c + s + i + j + f + d;
        text = all;
    }

    static void catches(int which) {
        try {
            if (which == 0) throw new IllegalArgumentException("caught");
            Object none = null;
            none.hashCode();
        } catch (RuntimeException e) {
            text = e.getClass().getName();
        }
    }

    static void holds() {
        synchronized (LOCK) {
            synchronized (NUMBERS) {
                count++;
            }
        }
    }

    static void works() {
        count += 10;
    }

    public static void main(String[] args) throws Exception {
        Square one = new Square(2, "one"), two = new Square(5, "two");
        SQUARES.add(one);
        SQUARES.add(two);
        adds(4, 5);
        counts(5);
        primitives(true, (byte) -1, 'x', (short) 300, 70000, 1L << 33, 1.5f, -0.25);
        catches(0);
        catches(1);
        holds();
        Thread worker = new Thread(Driven::works, "worker");
        worker.start();
        worker.join();
        System.out.println(text + " " + count + " " + total + " " + one.label + " " + NUMBERS[0]);
        two.fails("the end");
    }
}

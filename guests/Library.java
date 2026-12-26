import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/** The language and the JDK's own classes: prints what a real JVM prints, whatever the threads' order. */
public class Library {
    interface Shape {
        double area();

        default String said() {
            return getClass().getName() + " of " + area();
        }
    }

    static class Square implements Shape {
        final double side;

        Square(double side) {
            this.side = side;
        }

        public double area() {
            return side * side;
        }
    }

    static class Circle implements Shape {
        public double area() {
            return Math.PI;
        }

        @Override
        public String said() {
            return "round, " + Shape.super.said();
        }
    }

    static class Late {
        static final List<String> LOG = new ArrayList<>();
        static int value = started();

        static int started() {
            LOG.add("Late begins");
            return 7;
        }
    }

    enum Colour { RED, GREEN }

    static class Trouble extends Exception {
        final int code;

        Trouble(String message, int code, Throwable cause) {
            super(message, cause);
            this.code = code;
        }
    }

    static int thrown(int[] a, int i) throws Trouble {
        try {
            return a[i] / i;
        } catch (ArithmeticException e) {
            throw new Trouble("wrapped", i, e);
        } finally {
            a[0]++;
        }
    }

    static String kind(int v) {
        return switch (v) {
            case 1, 2, 3 -> "small";
            case 1000 -> "thousand";
            case -5 -> "negative";
            default -> "other";
        };
    }

    static String caught(Runnable r) {
        try {
            r.run();
            return "nothing";
        } catch (RuntimeException e) {
            return e.toString();
        }
    }

    static void exceptions() {
        int[] a = {5, 6, 7};
        try {
            System.out.println(thrown(a, 2));
            thrown(a, 0);
        } catch (Trouble e) {
            System.out.println(e.getMessage() + " " + e.code + " " + e.getCause() + " " + a[0]);
        }
        System.out.println(caught(() -> a[3] = 1));
        System.out.println(caught(() -> { int[] n = new int[a[0] - 100]; }));
        System.out.println(caught(() -> { Object[] o = new String[1]; o[0] = 1; }));
        System.out.println(caught(() -> { throw new IllegalStateException("on purpose"); }));
        try {
            Object o = null;
            o.hashCode();
        } catch (NullPointerException e) {
            System.out.println("null");
        }
        try {
            Object o = "text";
            Integer i = (Integer) o;
        } catch (ClassCastException e) {
            System.out.println("cast");
        }
    }

    static void numbers() {
        long big = 1L << 40;
        System.out.println(big + " " + big / 7 + " " + big % 1000 + " " + (big >>> 3 ^ -1L) + " " + (int) big + " " + Long.MIN_VALUE);
        double d = 0.1 + 0.2;
        System.out.println(d + " " + (float) d + " " + (long) 1e30 + " " + (int) Double.NaN + " " + 1.0 / 0 + " " + 7.5 % 2);
        System.out.println((byte) 200 + " " + (char) 66 + " " + (short) 70000 + " " + 'x' + 1 + " " + (0.0 == -0.0) + " " + (Double.NaN < 1));
        System.out.println(Integer.toHexString(-2) + " " + Long.parseLong("-123456789012") + " " + Integer.MAX_VALUE + 1);
        System.out.println(kind(2) + kind(1000) + kind(-5) + kind(9));
    }

    static void collections() {
        Map<String, Integer> m = new HashMap<>();
        Map<Integer, String> t = new TreeMap<>();
        for (int i = 0; i < 40; i++) {
            m.merge("k" + i % 7, i, Integer::sum);
            t.put(40 - i, "v" + i);
        }
        System.out.println(m);
        System.out.println(t.get(3) + " " + t.keySet().iterator().next() + " " + t.size());
        List<String> l = new ArrayList<>(List.of("pear", "fig", "apple"));
        l.sort(String::compareTo);
        System.out.println(l + " " + String.join("-", l) + " " + l.contains("fig") + " " + "naïve €".length());
        System.out.println(("naïve " + (char) 0x20ac).equals("naïve €") + " " + "a,b,,c".split(",").length);
        IntFunction<String> f = i -> "f" + i;
        Supplier<List<String>> s = ArrayList::new;
        System.out.println(f.apply(4) + s.get() + Colour.GREEN + Colour.values().length + Colour.RED.ordinal());
    }

    static synchronized void under(int[] c) {
        c[0]++;
    }

    static void threads() throws InterruptedException {
        AtomicInteger n = new AtomicInteger();
        AtomicLong wide = new AtomicLong();
        ReentrantLock lock = new ReentrantLock();
        Condition full = lock.newCondition();
        CountDownLatch done = new CountDownLatch(3);
        Map<Integer, Integer> shared = new ConcurrentHashMap<>();
        int[] c = new int[1];
        int[] held = new int[1];
        for (int t = 0; t < 3; t++) {
            int me = t;
            new Thread(() -> {
                for (int i = 0; i < 5; i++) {
                    n.incrementAndGet();
                    wide.addAndGet(1L << 33);
                    under(c);
                    shared.merge(i, me, Integer::sum);
                    lock.lock();
                    try {
                        held[0]++;
                        full.signalAll();
                    } finally {
                        lock.unlock();
                    }
                }
                done.countDown();
            }).start();
        }
        lock.lock();
        try {
            while (held[0] < 15) {
                full.await();
            }
        } finally {
            lock.unlock();
        }
        done.await();
        System.out.println(n + " " + wide + " " + c[0] + " " + held[0] + " " + shared);
    }

    public static void main(String[] args) throws Exception {
        System.out.println(new Square(1.5).said() + "; " + new Circle().said());
        Late.LOG.add("main uses Late");
        System.out.println(Late.LOG + " " + Late.value + " " + args.length);
        numbers();
        exceptions();
        collections();
        threads();
    }
}

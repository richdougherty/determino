package probe;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

/** One thread: fields, arrays, calls, exceptions, class initialization, lambdas, string concatenation, collections. */
public class Plain {
    interface Shape {
        double area();

        default String name() {
            return getClass().getSimpleName();
        }
    }

    record Circle(double r) implements Shape {
        public double area() {
            return 3 * r * r;
        }
    }

    static class Square implements Shape {
        final int side;
        static int made;

        static {
            made = 100;
        }

        Square(int side) {
            this.side = side;
            made++;
        }

        public double area() {
            return side * side;
        }
    }

    static int fib(int n) {
        return n < 2 ? n : fib(n - 1) + fib(n - 2);
    }

    static String tryIt(int k) {
        try {
            int[] a = new int[2];
            if (k == 0) {
                return "ok" + a[k];
            }
            if (k == 1) {
                return "" + a[5];
            }
            if (k == 2) {
                Object o = "s";
                return "" + (Integer) o;
            }
            if (k == 3) {
                String s = null;
                return "" + s.length();
            }
            if (k == 4) {
                return "" + (10 / (k - 4));
            }
            throw new IllegalStateException("custom " + k);
        } catch (ArrayIndexOutOfBoundsException e) {
            return "AIOOBE";
        } catch (ClassCastException e) {
            return "CCE";
        } catch (NullPointerException e) {
            return "NPE";
        } catch (ArithmeticException e) {
            return "AE:" + e.getMessage();
        } catch (RuntimeException e) {
            return "RE:" + e.getMessage();
        } finally {
            Square.made += 1000;
        }
    }

    public static Object run() {
        StringBuilder out = new StringBuilder();
        out.append(fib(15)).append(' ');
        List<Shape> shapes = new ArrayList<>();
        shapes.add(new Square(3));
        shapes.add(new Circle(2));
        double total = 0;
        for (Shape s : shapes) {
            total += s.area();
            out.append(s.name()).append(' ');
        }
        out.append(total).append(' ').append(Square.made).append(' ');
        for (int k = 0; k < 6; k++) {
            out.append(tryIt(k)).append(' ');
        }
        out.append(Square.made).append(' ');
        Function<Integer, Integer> twice = x -> x * 2;
        BiFunction<Integer, Integer, Integer> sum = Integer::sum;
        Supplier<List<String>> maker = ArrayList::new;
        int base = 7;
        Function<Integer, String> show = x -> "<" + (x + base) + ">";
        List<String> l = maker.get();
        l.add(show.apply(sum.apply(twice.apply(4), 1)));
        out.append(l).append(' ');
        Map<String, Integer> m = new HashMap<>();
        for (String w : "the quick brown fox jumps over the lazy dog the end".split(" ")) {
            m.merge(w, 1, Integer::sum);
        }
        out.append(m.get("the")).append(m.size()).append(' ');
        long big = 1L << 40;
        char c = 'x';
        out.append("s" + big + c + 1.5f + true + null + 2.25 + (byte) -3);
        long[][] grid = new long[3][4];
        grid[2][3] = 9;
        out.append(' ').append(grid[2][3] + grid.length + grid[0].length);
        out.append(' ').append(String.valueOf(new char[] {'h', 'i'}).toUpperCase()).append("é\u4e2d".length());
        return out.toString();
    }
}

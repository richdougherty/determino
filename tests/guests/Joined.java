/** What the JVM's quick compiler makes of two loads of one place, for two threads: `a` stores x and then y, `b` loads x, y
 * and x again. If its last digit is less than the one before, the second load of x gave what the first had. */
public class Joined {
    abstract static class Stores extends Shapes.Shape {
        static int first, second;
        /** So many turns a loop has at most. */
        static int most = 3;
        int a() { x = 1; y = 1; return 0; }
    }

    static final class Plain extends Stores {
        int b() { int i = x, j = y; return 10 * j + x + 100 * i; }
        public static void main(String[] args) throws Exception { new Plain().run(new Plain()); }
    }

    /** With a branch, a new object, a cast and the current thread between. */
    static final class Between extends Stores {
        static Object kept;
        int b() {
            int i = x, j = y;
            if (j == 1) { kept = new Object(); }
            if (Thread.currentThread() == null) { j = 5; }
            return 10 * j + ((Shapes.Shape) this).x + 100 * i;
        }
        public static void main(String[] args) throws Exception { new Between().run(new Between()); }
    }

    static final class Statics extends Stores {
        int a() { first = 1; second = 1; return 0; }
        int b() { int i = first, j = second; return 10 * j + first + 100 * i; }
        void run(Shapes.Shape one) throws Exception { one.a(); one.b(); first = second = 0; run(); }
        public static void main(String[] args) throws Exception { new Statics().run(new Statics()); }
    }

    static final class Elements extends Stores {
        int a() { int[] to = all; to[0] = 1; to[1] = 1; return 0; }
        int b() { int[] of = all; int i = of[0], j = of[1]; return 10 * j + of[0] + 100 * i; }
        public static void main(String[] args) throws Exception { new Elements().run(new Elements()); }
    }

    /** By methods that branch, throw, go through arrays and call each other. */
    static final class ByMethods extends Stores {
        int get(boolean first) { if (first) { return x; } return y; }
        static int of(Shapes.Shape s, boolean first) { return s == null ? -1 : first ? s.x : ((Stores) s).all.length + s.y - 2; }
        static Object make(int n) { return n < 0 ? null : new Object(); }
        int b() {
            int i = get(true), j = of(this, false);
            kept = make(j);
            return 10 * j + of(this, true) + 100 * i;
        }
        static Object kept;
        public static void main(String[] args) throws Exception { new ByMethods().run(new ByMethods()); }
    }

    /** Small methods that throw, within an expression, and what the trace says. */
    static final class Throws extends Stores {
        static int element(int[] of, int i) { return of[i]; }
        static int divides(int a, int b) { return a / b; }
        static long wide(long a, long b) { if (a > 5) { return a % b; } return a; }
        static int field(Shapes.Shape s) { return s.x; }
        static void puts(Object[] to, Object o) { to[0] = o; }
        static String casts(Object o) { return (String) o; }
        static int checks(int n) { if (n < 0) { throw new IllegalArgumentException("n is " + n); } return n; }
        static int[] news(int n) { return new int[n]; }
        static int adds(int[] of, int n) { return n < 0 ? 0 : of[n] + adds(of, n - 1); }
        static int twice(int[] of, int i) { return 7 + element(of, i); }
        static int nested(int n, int[] of, int i) { return n * 1000 + twice(of, i) * 2; }
        static String does(int what, int[] of, Shapes.Shape s) {
            long before = 12345678901L; int n = 0;
            try {
                switch (what) {
                    case 0: n = 3 + element(of, 1); break;
                    case 1: n = 3 + element(of, 2); break;
                    case 2: n = 3 + element(null, 2); break;
                    case 3: n = 4 * divides(9, of[0]); break;
                    case 4: before += wide(7, of[0]); break;
                    case 5: before += wide(3, of[0]); break;
                    case 6: n = 5 - field(s); break;
                    case 7: puts(new String[1], 5); break;
                    case 8: n = casts(5).length(); break;
                    case 9: n = checks(-3); break;
                    case 10: n = 1 + nested(2, of, 5); break;
                    case 11: n = 1 + nested(2, of, 1); break;
                    case 12: n = 1 + news(-4).length; break;
                    case 13: n = 5 + adds(new int[] {1, 2, 3}, 2); break;
                    case 14: n = 5 + adds(new int[2], 2); break;
                }
                return n + " " + before;
            } catch (RuntimeException e) {
                StringBuilder all = new StringBuilder(n + " " + before + " " + e.getMessage());
                for (StackTraceElement t : e.getStackTrace()) { all.append(' ').append(t.getMethodName()).append(':').append(t.getLineNumber()); }
                return all.toString();
            }
        }
        int b() { return 0; }
        public static void main(String[] args) throws Exception {
            for (int round = 0; round < 2; round++) {
                for (int i = 0; i < 15; i++) { System.out.println(does(i, new int[2], null)); }
            }
        }
    }

    /** Loaded before an exception and in its handler. */
    static final class Handler extends Stores {
        int b() {
            int i = x, j = y;
            try {
                return NONE[j];
            } catch (NullPointerException e) {
                return 10 * j + x + 100 * i;
            }
        }
        static int[] NONE;
        public static void main(String[] args) throws Exception { new Handler().run(new Handler()); }
    }

    /** The same, but with a branch between the load and the `try`. */
    static final class HandlerLater extends Stores {
        int b() {
            int i = x, j = y;
            if (j < 2) { kept = 4; }
            try {
                return NONE[j];
            } catch (NullPointerException e) {
                return 10 * j + x + 100 * i;
            }
        }
        static int kept;
        static int[] NONE;
        public static void main(String[] args) throws Exception { new HandlerLater().run(new HandlerLater()); }
    }

    static int[] some = new int[2];
    static int more;

    /** Methods with a `try`: their handlers go on, return, or throw again. */
    static void goesOn(int j) { try { some[j] = 1; } catch (ArrayIndexOutOfBoundsException e) { more = 1; } }
    static int returns(int j) { try { return some[j]; } catch (ArrayIndexOutOfBoundsException e) { return -1; } }
    static void throwsAgain(int j) { try { some[j] = 1; } finally { more = 2; } }

    static final class ByTry extends Stores {
        int b() {
            int i = x, j = y;
            throwsAgain(j);
            int k = x;
            if (returns(j) < 0) { more = 3; }
            return 10 * j + (k & x) + 100 * i;
        }
        public static void main(String[] args) throws Exception { new ByTry().run(new ByTry()); }
    }

    static final class AfterTry extends Stores {
        int b() { int i = x, j = y; goesOn(j); return 10 * j + x + 100 * i; }
        public static void main(String[] args) throws Exception { new AfterTry().run(new AfterTry()); }
    }

    static final class AfterTryLater extends Stores {
        int b() { int i = x, j = y; if (j < 2) { more = 4; } goesOn(j); return 10 * j + x + 100 * i; }
        public static void main(String[] args) throws Exception { new AfterTryLater().run(new AfterTryLater()); }
    }

    /** What methods with a `try` give, also when something is thrown in them. */
    static final class Catches {
        static int twice(int j) { int n = returns(j); try { goesOn(j); throwsAgain(j); return n + 10; } catch (RuntimeException e) { return n - 10; } }
        static String all(int j) {
            StringBuilder s = new StringBuilder();
            s.append(5 + returns(j)).append(' ').append(100 * twice(j) + returns(j));
            try { throwsAgain(j); s.append(" none"); } catch (RuntimeException e) { s.append(' ').append(e.getMessage()).append(' ').append(e.getStackTrace()[1]); }
            return s.append(' ').append(more).toString();
        }
        public static void main(String[] args) {
            for (int n = 0; n < 2; n++) { for (int j = 0; j < 4; j++) { System.out.println(all(j)); } more = 0; some = new int[2]; }
        }
    }

    /** What stands between two loads: a volatile load, a store of the same field, a monitor, a call. */
    static final class Volatile extends Stores {
        int a() { x = 1; v = 1; return 0; }
        int b() { int i = x, j = v; return 10 * j + x + 100 * i; }
        public static void main(String[] args) throws Exception { new Volatile().run(new Volatile()); }
    }

    static final class Same extends Stores {
        static final Shapes.Shape OTHER = new Plain();
        int b() { int i = x, j = y; OTHER.x = 5; return 10 * j + x + 100 * i; }
        public static void main(String[] args) throws Exception { new Same().run(new Same()); }
    }

    static final class Locks extends Stores {
        int b() { int i = x, j = y; synchronized (this) { return 10 * j + x + 100 * i; } }
        public static void main(String[] args) throws Exception { new Locks().run(new Locks()); }
    }

    static final class Calls extends Stores {
        static synchronized void calls() { }
        int b() { int i = x, j = y; calls(); return 10 * j + x + 100 * i; }
        public static void main(String[] args) throws Exception { new Calls().run(new Calls()); }
    }

    /** A load ahead of the loop, and one in each turn. */
    static final class Waits extends Stores {
        int a() { x = 1; return 0; }
        int b() { int n = x, i = 0; while (x == n) { y = 1; if (++i == most) { return 2; } } return 1; }
        void run(Shapes.Shape one) throws Exception { one.a(); one.b(); most = 0; run(); }
        public static void main(String[] args) throws Exception { new Waits().run(new Waits()); }
    }

    /** The same without the load ahead of it. */
    static final class WaitsAlone extends Stores {
        int a() { x = 1; return 0; }
        int b() { int i = 0; while (x == 0) { y = 1; if (++i == most) { return 2; } } return 1; }
        void run(Shapes.Shape one) throws Exception { one.b(); one.a(); most = 0; run(); }
        public static void main(String[] args) throws Exception { new WaitsAlone().run(new WaitsAlone()); }
    }

    /** A loop of 8 blocks. */
    static final class WaitsIn8 extends Stores {
        int a() { x = 1; return 0; }
        int b() { int n = x, i = 0; while (x == n) { if (i == 7) { y = 1; } if (i == -5) { return 5; } if (i == -6) { return 6; } if (++i == most) { return 2; } } return 1; }
        void run(Shapes.Shape one) throws Exception { most = 13; one.b(); one.a(); most = 0; run(); }
        public static void main(String[] args) throws Exception { new WaitsIn8().run(new WaitsIn8()); }
    }

    /** A loop of 9 blocks. */
    static final class WaitsIn9 extends Stores {
        int a() { x = 1; return 0; }
        int b() { int n = x, i = 0; while (x == n) { if (i == 7) { y = 1; } if (i == -5) { return 5; } if (i == -6) { return 6; } if (i == -7) { return 7; } if (++i == most) { return 2; } } return 1; }
        void run(Shapes.Shape one) throws Exception { most = 13; one.b(); one.a(); most = 0; run(); }
        public static void main(String[] args) throws Exception { new WaitsIn9().run(new WaitsIn9()); }
    }

    /** With a lambda that has something of the method's, and one that has nothing. */
    static final class Captures extends Stores {
        static Runnable kept;
        int b() { int i = x, j = y; kept = () -> second = j; return 10 * j + x + 100 * i; }
        public static void main(String[] args) throws Exception { new Captures().run(new Captures()); }
    }

    static final class CapturesNothing extends Stores {
        static Runnable kept;
        int b() { int i = x, j = y; kept = () -> second = 1; return 10 * j + x + 100 * i; }
        public static void main(String[] args) throws Exception { new CapturesNothing().run(new CapturesNothing()); }
    }

    interface Kind { default int kind() { return 0; } }
    interface KindOfTwo { default int kind() { return 0; } }
    static final class OfOne implements Kind { }
    static final class First implements KindOfTwo { }
    static final class Second implements KindOfTwo { }

    /** With a call by an interface that one class implements, and by one that two do. */
    static final class ByOnly extends Stores {
        static final Kind of = new OfOne();
        int b() { int i = x, j = y; j += of.kind(); return 10 * j + x + 100 * i; }
        public static void main(String[] args) throws Exception { new ByOnly().run(new ByOnly()); }
    }

    static final class ByOneOfTwo extends Stores {
        static final KindOfTwo of = new First(), other = new Second();
        int b() { int i = x, j = y; j += of.kind(); return 10 * j + x + 100 * i; }
        public static void main(String[] args) throws Exception { new ByOneOfTwo().run(new ByOneOfTwo()); }
    }
}

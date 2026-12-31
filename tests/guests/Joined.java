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
}

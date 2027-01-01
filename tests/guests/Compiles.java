/** Small methods for the compiler, each called with several arguments; what they give and leave behind is printed. */
public class Compiles {
    static class Box {
        int a, b, c;
        volatile int v;
        long wide;
        byte small;
        boolean yes;
        char letter;
        Box next;
        final int fixed;
        final int[] all = new int[8];

        Box(int fixed) {
            this.fixed = fixed;
        }

        int a() {
            return a;
        }

        void both(int x) {
            a = x;
            b = x + 1;
        }

        synchronized int counts() {
            return ++c;
        }

        @Override
        public String toString() {
            return a + " " + b + " " + c + " " + v + " " + wide + " " + small + " " + yes + " " + (int) letter + " " + fixed + " " + java.util.Arrays.hashCode(all);
        }
    }

    interface Shape {
        int area(int x);
    }

    static class Square implements Shape {
        public int area(int x) {
            return x * x;
        }
    }

    static int total;
    static final int[] NUMBERS = {5, 3, 8, 1};
    static final Shape SHAPE = new Square();

    static int loads(Box p, int x) {
        int a = p.a;
        int b = p.b;
        return a - b + p.c;
    }

    static int again(Box p, int x) {
        int a = p.a;
        int b = p.b;
        return a * 100 + b * 10 + p.a;
    }

    static int stores(Box p, int x) {
        p.a = x;
        p.b = x + 1;
        p.a = x + 2;
        p.c = p.a;
        return p.b;
    }

    static int kinds(Box p, int x) {
        p.small = (byte) (x * 100);
        p.letter = (char) (x - 2);
        p.yes = (x & 1) == 1;
        p.wide = 1L << x + 30;
        return p.small + p.letter + (p.yes ? 7 : 0) + (int) (p.wide >>> 20);
    }

    static int branches(Box p, int x) {
        p.a = x;
        if (x > 1) {
            p.b = 5;
        } else if (x == 1) {
            return p.a + p.b;
        } else {
            p.a = 9;
        }
        return p.a * p.b;
    }

    static int orders(Box p, int x) {
        int a = p.a;
        p.v = x;
        int b = p.b;
        int v = p.v;
        p.a = b;
        return a + 10 * b + 100 * v + 1000 * p.a;
    }

    static int locks(Box p, int x) {
        synchronized (p) {
            p.a += x;
            synchronized (p) {
                p.b += x;
            }
        }
        synchronized (p) {
            p.c = p.a + p.b;
        }
        return p.c;
    }

    static int loop(Box p, int x) {
        int sum = 0;
        for (int i = 0; i < x; i++) {
            sum += p.a;
            p.b = i;
        }
        p.c = sum;
        return sum + p.b;
    }

    static int behind(Box p, int x) {
        int i = 0;
        do {
            p.a = 7;
            p.b = i;
            i += p.c + 1;
        } while (i < x);
        return i;
    }

    /** The step is on one way only, so neither test of it counts the turns. */
    static int sometimes(Box p, int x) {
        int n = 0;
        for (int i = 0; i < x; ) {
            if (p.a > n) {
                i++;
                continue;
            }
            if (i >= 5) {
                break;
            }
            n++;
        }
        return n;
    }

    static int nested(Box p, int x) {
        int sum = 0;
        for (int i = 0; i < x; i++) {
            for (int j = i; j > 0; j--) {
                if (j == 2) {
                    continue;
                }
                sum += NUMBERS[j] * p.b;
                total = sum;
            }
        }
        return sum;
    }

    static int elements(Box p, int x) {
        int[] all = {x, 2, 3};
        all[1] = all[0] + all[2];
        all[x] = all[1] / (x - 1);
        return all[0] * 100 + all[1] * 10 + all[2];
    }

    static int fails(Box p, int x) {
        int a = p.a;
        try {
            p.b = x;
            p.c = NUMBERS[x + 2];
            return a / x;
        } catch (ArithmeticException e) {
            return p.b - a;
        } catch (ArrayIndexOutOfBoundsException e) {
            return -a;
        }
    }

    static int calls(Box p, int x) {
        p.both(x);
        int a = p.a();
        Box q = new Box(x);
        q.next = p;
        q.a = p.fixed;
        return a + q.next.b + q.a + SHAPE.area(x) + p.counts() + q.fixed;
    }

    static int follows(Box p, int x) {
        int n = 0;
        while (p != null) {
            n += p.fixed;
            p = p.next;
        }
        return n;
    }

    static int chooses(Box p, int x) {
        switch (x) {
            case 0:
                p.a = 1;
            case 1:
                p.b = 2;
                break;
            case 3:
                return p.a;
            default:
                p.c = 4;
        }
        long l = p.wide;
        double d = l * 0.5;
        return (int) (d + p.b);
    }

    /** The groups of its turns end where an int does. */
    static int sums(Box p, int x) {
        int turns = 0;
        for (int i = Integer.MAX_VALUE - 5; i < Integer.MAX_VALUE - 4 + x; i += 2) {
            p.a += i;
            p.b += p.a;
            turns++;
        }
        for (int i = 3 * x; i > 0; i--) {
            p.c += i;
            total += p.c;
        }
        return turns;
    }

    /** To the end of an array. */
    static int ends(Box p, int x) {
        int[] all = new int[x + 1];
        for (int i = 0; i < all.length; i++) {
            p.a += i;
            all[i] = p.a;
        }
        return all[x];
    }

    /** Nobody else can come by what it makes. */
    static int owns(Box p, int x) {
        Box q = new Box(x);
        q.v = p.a;
        q.b = p.b;
        p.c = 0;
        synchronized (q) {
            for (int i = 0; i < 2 * x; i++) {
                q.a += i;
                q.v = q.a + p.b;
                p.c += q.counts();
            }
        }
        return q.a + q.v + q.b + q.c + q.fixed + (int) q.wide;
    }

    static int kept(Box p, int x) {
        Box q = new Box(x);
        return q.fixed;
    }

    /** The value is that from before the branch, though it is needed only behind it. */
    static int before(Box p, int x) {
        int a = p.a;
        if (x > 1) {
            p.a = 7;
        }
        return a + p.b;
    }

    /** It can fail with the lock taken twice. */
    static int within(Box p, int x) {
        synchronized (p) {
            synchronized (p) {
                p.a = 6 / x;
            }
            p.b += p.a;
        }
        return p.b;
    }

    /** Each turn takes what another one stores. */
    static int shifts(Box p, int x) {
        int[] all = p.all;
        for (int i = 0; i < 7; i++) {
            all[i] = all[i + 1] - all[i] / 2;
        }
        return x;
    }

    static int adds(Box p, int x) {
        int[] all = p.all;
        for (int i = 1; i < 8; i++) {
            all[i] += all[i - 1];
        }
        return x;
    }

    static int skips(Box p, int x) {
        int[] all = p.all;
        for (int i = 2; i < 8; i += 2) {
            all[i - 1] = i;
            all[i - 2] = all[i] + x;
        }
        return x;
    }

    static final byte[] BYTES = new byte[9];
    static final boolean[] FLAGS = new boolean[8];
    static final char[] LETTERS = new char[8];
    static final short[] SHORTS = new short[8];
    static final long[] LONGS = new long[9];
    static final double[] DOUBLES = new double[8];
    static final Object[] OBJECTS = new Object[8];

    /** One loop for each kind of array. */
    static int arrays(Box p, int x) {
        for (int i = 0; i < 8; i++) { BYTES[i] = (byte) (x * i); }
        for (int i = 0; i < 8; i++) { FLAGS[i] = p.a > i; }
        for (int i = 0; i < 8; i++) { LETTERS[i] = (char) (BYTES[i] + 1); }
        for (int i = 0; i < 8; i++) { SHORTS[i] = (short) (LETTERS[i] - x); }
        int sum = 0;
        for (int i = 0; i < 8; i++) { sum += BYTES[i] + SHORTS[i]; }
        return sum;
    }

    /** And for the bigger ones. */
    static int bigger(Box p, int x) {
        for (int i = 0; i < 8; i++) { LONGS[i] = SHORTS[i] + LONGS[i + 1]; }
        for (int i = 7; i >= 0; i--) { DOUBLES[i] = LONGS[i] / 2.0; }
        for (int i = 0; i < 8; i++) { OBJECTS[i] = p; }
        double all = 0;
        for (int i = 0; i < 8; i++) { all += DOUBLES[i] + (FLAGS[i] ? 1 : 0) + (OBJECTS[i] == p ? 10 : 0); }
        return (int) all;
    }

    /** The last turns fail. */
    static int over(Box p, int x) {
        int[] all = p.all;
        for (int i = 0; i < 12; i++) {
            all[i] = x;
        }
        return x;
    }

    /** What ends the loop is a jump to the instruction right behind it, and so is all of the switch. */
    static int onwards(Box p, int x) {
        int left = p.a + x, found;
        for (;;) {
            if (left > 2) {
                left--;
            } else {
                found = left;
                break;
            }
        }
        switch (found) {
            default:
        }
        return found + p.b;
    }

    interface Method {
        int run(Box p, int x);
    }

    /** Regions of one monitor with ways out between them: by an arm, a return, an exception. */
    static int joins(Box p, int x) {
        int n = p.counts();
        p.a = x;
        n = 3 * n + p.counts();
        if (x == 0) {
            p.b = n;
            n += p.counts();
        } else if (x == 1) {
            return n + p.fixed;
        }
        p.b += p.all[x];
        n = 3 * n + p.counts();
        p.wide = 12 / (x - 3);
        if (x == 2) {
            n = 3 * n + p.counts();
        } else {
            p.c++;
            n = 5 * n + p.counts();
        }
        synchronized (p) {
            n += p.counts();
        }
        return n;
    }

    static final sun.misc.Unsafe U;
    static final long A, WIDE, IN_BYTES = sun.misc.Unsafe.ARRAY_BYTE_BASE_OFFSET, IN_INTS = sun.misc.Unsafe.ARRAY_INT_BASE_OFFSET;
    static final long OUTSIDE;

    static {
        try {
            java.lang.reflect.Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            U = (sun.misc.Unsafe) f.get(null);
            A = U.objectFieldOffset(Box.class.getDeclaredField("a"));
            WIDE = U.objectFieldOffset(Box.class.getDeclaredField("wide"));
            OUTSIDE = U.allocateMemory(32);
        } catch (ReflectiveOperationException e) {
            throw new Error(e);
        }
    }

    /** Accesses by Unsafe of all kinds, of which some are to one place under two names or of two sizes. */
    static int directly(Box p, int x) {
        Object any = x % 2 == 0 ? p : p.next;
        byte[] bytes = new byte[16];
        p.a = x + 5;
        int n = U.getInt(any, A);
        p.a = x + 6;
        U.putInt(p, A, U.getInt(p, A) + p.a);
        n = 3 * n + p.a + U.getInt(any, A);
        U.putLong(p, WIDE, p.wide * 3 + n);
        p.b = (int) U.getLong(any, WIDE);
        U.putInt(any, A, n + x);
        n = 3 * n + p.a;
        U.putLong(OUTSIDE, 0x0102030405060708L * (x + 1));
        U.putInt(OUTSIDE + 4, n);
        n = 5 * n + (int) (U.getLong(OUTSIDE) >>> 24) + U.getByte(OUTSIDE + 5);
        U.putInt(bytes, IN_BYTES + 4, n);
        bytes[5] = (byte) x;
        n = 3 * n + U.getInt(bytes, IN_BYTES + 4) + U.getShort(bytes, IN_BYTES + 5) + bytes[6];
        U.putInt(p.all, IN_INTS + 4L * x, n);
        n = 3 * n + p.all[x];
        p.all[x] = 7;
        n = 3 * n + U.getInt(p.all, IN_INTS + 4L * x);
        for (int i = 0; i < 4; i++) {
            U.putInt(OUTSIDE + 8 + 4 * i, n + i);
            p.a += U.getInt(any, A);
            n = 3 * n + U.getInt(OUTSIDE + 8) + p.a;
            U.putByte(bytes, IN_BYTES + i, (byte) n);
            n += U.getInt(bytes, IN_BYTES);
        }
        byte[] some = x % 3 == 0 ? null : bytes;
        long at = some == null ? OUTSIDE + 16 : IN_BYTES + x;
        U.putInt(some, at, n);
        n = 3 * n + U.getInt(some, at) + bytes[x] + (some == null ? U.getInt(at) : some[x + 1]);
        U.putDouble(OUTSIDE + 8, n);
        p.wide += (long) U.getDouble(null, OUTSIDE + 8);
        return n;
    }

    /** Lambdas that keep values of one word and of two. One of them is made for each turn, and one may be made for nothing. */
    static int captures(Box p, int x) {
        long wide = p.wide + x;
        java.util.function.IntUnaryOperator last = i -> i;
        for (int i = 0; i <= x; i++) {
            int turn = i;
            java.util.function.IntUnaryOperator before = last;
            last = y -> before.applyAsInt(y) + (int) (wide * turn) + p.a++;
        }
        java.util.function.LongSupplier unused = () -> wide + p.b;
        if (x == 2) {
            p.b = (int) unused.getAsLong();
        }
        return last.applyAsInt(x) + p.a;
    }

    static final Method[] ALL = {
        Compiles::loads, Compiles::again, Compiles::stores, Compiles::kinds, Compiles::branches, Compiles::orders,
        Compiles::locks, Compiles::loop, Compiles::behind, Compiles::nested, Compiles::elements, Compiles::fails,
        Compiles::calls, Compiles::follows, Compiles::chooses, Compiles::sums, Compiles::owns, Compiles::kept, Compiles::before, Compiles::within, Compiles::ends,
        Compiles::shifts, Compiles::adds, Compiles::skips, Compiles::over, Compiles::arrays, Compiles::bigger,
        Compiles::onwards, Compiles::captures, Compiles::joins, Compiles::directly,
    };

    static String one(Method m, int x) {
        Box p = new Box(3);
        p.a = 4;
        p.b = 6;
        p.wide = 9;
        p.next = new Box(2);
        for (int i = 0; i < 8; i++) {
            p.all[i] = i * i + x;
        }
        String result;
        try {
            result = "" + m.run(p, x);
        } catch (RuntimeException e) {
            result = e.getClass().getSimpleName() + " " + e.getStackTrace()[0].getLineNumber();
        }
        return result + ": " + p + " " + total + (Thread.holdsLock(p) ? " held" : "");
    }

    static void round() {
        for (int m = 0; m < ALL.length; m++) {
            for (int x = 0; x < 4; x++) {
                System.out.println(m + "(" + x + ") " + one(ALL[m], x));
            }
        }
        System.out.println(ALL[0] == null ? "" : "null: " + nothing());
    }

    static String nothing() {
        try {
            return "" + ALL[1].run(null, 0);
        } catch (NullPointerException e) {
            return e.getMessage() + " " + e.getStackTrace()[0].getLineNumber();
        }
    }

    public static void main(String[] args) {
        round();
        round();
    }
}

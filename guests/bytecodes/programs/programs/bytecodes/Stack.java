package programs.bytecodes;

/**
 * The instructions that only move what is on the operand stack (JVMS 6.5: pop, pop2, dup, dup_x1, dup_x2, dup2,
 * dup2_x1, dup2_x2), in the shapes javac makes them in. A long or double is one value of two places, and the same
 * instruction does different things by what is there. {@code swap}, {@code nop} and the shapes javac never makes
 * are in the assembled programs.
 */
public final class Stack {
    static final class Box {
        int i;
        long l;
        double d;
        Box next;
    }

    static int id(int x) { return x; }
    static long idl(long x) { return x; }

    public static String popDropsACallsAnswer() {
        id(1);
        idl(2);
        Doubles.id(3);
        return "dropped";
    }

    public static String dupForANewObject() {
        Box b = new Box();
        b.i = id(7);
        return "" + b.i;
    }

    static int storeField(Box b, int v) { return b.i = v; }
    static long storeWideField(Box b, long v) { return b.l = v; }
    static int storeElement(int[] a, int i, int v) { return a[i] = v; }
    static long storeWideElement(long[] a, int i, long v) { return a[i] = v; }
    static double storeDoubleElement(double[] a, int i, double v) { return a[i] = v; }

    public static String dupX1UnderAnObject() {
        Box b = new Box();
        return storeField(b, 5) + "," + b.i;
    }

    public static String dup2X1ALongUnderAnObject() {
        Box b = new Box();
        return storeWideField(b, 1L << 40) + "," + b.l;
    }

    public static String dupX2UnderAnArrayAndIndex() {
        int[] a = new int[2];
        return storeElement(a, 1, 9) + "," + a[0] + "," + a[1];
    }

    public static String dup2X2ALongUnderAnArrayAndIndex() {
        long[] a = new long[2];
        double[] d = new double[2];
        return storeWideElement(a, 1, -(1L << 40)) + "," + a[0] + "," + a[1] + "," + storeDoubleElement(d, 0, 2.5) + "," + d[0] + "," + d[1];
    }

    public static String dup2OfTwoValues() {
        int[] a = {1, 2, 3};
        a[id(1)] += 10;
        a[2] <<= 3;
        return a[0] + "," + a[1] + "," + a[2];
    }

    public static String dup2OfOneLong() {
        long l = idl(5);
        long m = l = idl(1L << 33);
        Box b = new Box();
        b.l += 7;
        b.d += 1.5;
        return l + "," + m + "," + b.l + "," + b.d;
    }

    static int postIncrementField(Box b) { return b.i++; }
    static int preIncrementField(Box b) { return ++b.i; }
    static long postIncrementWideField(Box b) { return b.l++; }
    static int postIncrementElement(int[] a, int i) { return a[i]++; }
    static long postIncrementWideElement(long[] a, int i) { return a[i]++; }
    static long preIncrementWideElement(long[] a, int i) { return ++a[i]; }

    public static String incrementsWhereTheyStand() {
        Box b = new Box();
        int[] a = {10, 20};
        long[] w = {100, 200};
        return postIncrementField(b) + "," + preIncrementField(b) + "," + b.i + "," + postIncrementWideField(b) + "," + b.l + "," + postIncrementElement(a, 1) + "," + a[1] + ","
                + postIncrementWideElement(w, 0) + "," + preIncrementWideElement(w, 0) + "," + w[0];
    }

    public static String chainedStores() {
        Box b = new Box();
        b.next = new Box();
        int x, y;
        long p, q;
        x = y = b.i = b.next.i = id(4);
        p = q = b.l = b.next.l = idl(-9);
        return x + "," + y + "," + b.i + "," + b.next.i + "," + p + "," + q + "," + b.l + "," + b.next.l;
    }

    private Stack() {}
}

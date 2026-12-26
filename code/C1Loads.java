/** What C1 does with plain loads: in a loop, behind an equal load, and after a store with volatile accesses between. */
public class C1Loads {
    boolean flag; int a; volatile int v, w; static int sink;
    /** A loop on a plain field: is the load in the loop? */
    static int spin(C1Loads s, int n) { int k = 0; while (!s.flag) { if (++k >= n) break; } return k; }
    /** The same behind an equal load. */
    static int spinBehindLoad(C1Loads s, int n) { int k = 0; if (!s.flag) { while (!s.flag) { if (++k >= n) break; } } return k; }
    /** A store, a volatile store, a volatile load, a load of the first field. */
    static int forwardOverVolatiles(C1Loads s) { s.a = 1; s.w = 1; int t = s.v; return s.a + t; }
    /** Two loads of a plain field with a volatile load between. */
    static int twoLoadsVolatileBetween(C1Loads s) { int r1 = s.a; int t = s.v; return r1 + s.a + t; }
    public static void main(String[] args) { int n = Integer.parseInt(args[0]); int k = 0; C1Loads s = new C1Loads();
        for (int i = 0; i < n; i++) { s.flag = (i & 1) == 0; k += spin(s, 3) + spinBehindLoad(s, 3) + forwardOverVolatiles(s) + twoLoadsVolatileBetween(s); }
        sink = k; System.out.println("ran " + n); }
}

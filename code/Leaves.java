/** Short methods, to read from C2's machine code which loads and stores it leaves out. */
public class Leaves {
    int x, y; volatile int v; static int sink;
    static int writeBack(Leaves s) { int r = s.x; s.x = r; return r; }
    static int writeBackOtherBetween(Leaves s) { int r = s.x; s.y = 7; s.x = r; return r; }
    static int writeBackSameFieldBetween(Leaves s, Leaves t) { int r = s.x; t.x = 7; s.x = r; return r; }
    static int writeBackVolatileBetween(Leaves s) { int r = s.x; s.v = 7; s.x = r; return r; }
    static int writeBackVolatile(Leaves s) { int r = s.v; s.v = r; return r; }
    static int forward(Leaves s) { s.x = 5; return s.x; }
    static int forwardVolatile(Leaves s) { s.v = 5; return s.v; }
    static int forwardOverOtherObject(Leaves s, Leaves t) { s.x = 5; t.x = 6; return s.x; }
    static int forwardOverVolatile(Leaves s) { s.x = 5; s.v = 6; return s.x; }
    static int twoLoads(Leaves s) { int a = s.x; int b = s.x; return a * 31 + b; }
    static int twoLoadsOtherFieldStored(Leaves s, Leaves t) { int a = s.x; t.y = 7; int b = s.x; return a * 31 + b; }
    static int twoLoadsSameFieldStored(Leaves s, Leaves t) { int a = s.x; t.x = 7; int b = s.x; return a * 31 + b; }
    static int twoLoadsVolatileBetween(Leaves s) { int a = s.x; int c = s.v; int b = s.x; return a * 31 + b + c; }
    static void deadStore(Leaves s) { s.x = 5; s.x = 6; }
    static int deadStoreLoadBetween(Leaves s, Leaves t) { s.x = 5; int r = t.x; s.x = 6; return r; }
    static void deadStoreOtherBetween(Leaves s) { s.x = 5; s.y = 7; s.x = 6; }
    static void deadStoreVolatileBetween(Leaves s) { s.x = 5; s.v = 7; s.x = 6; }
    static int unusedVolatile(Leaves s) { int u = s.v; return s.x; }
    static int usedVolatile(Leaves s) { return s.v + s.x; }
    public static void main(String[] a) { int k = 0; int n = Integer.parseInt(a[0]);
        for (int i = 0; i < n; i++) { Leaves s = new Leaves(), t = (i & 1) == 0 ? s : new Leaves();
            k += writeBack(s) + writeBackOtherBetween(s) + writeBackSameFieldBetween(s, t) + writeBackVolatileBetween(s) + writeBackVolatile(s) + forward(s) + forwardVolatile(s)
              + forwardOverOtherObject(s, t) + forwardOverVolatile(s) + twoLoads(s) + twoLoadsOtherFieldStored(s, t) + twoLoadsSameFieldStored(s, t) + twoLoadsVolatileBetween(s)
              + deadStoreLoadBetween(s, t) + unusedVolatile(s) + usedVolatile(s); deadStore(s); deadStoreOtherBetween(s); deadStoreVolatileBetween(s); }
        sink = k; System.out.println("ran " + n); }
}

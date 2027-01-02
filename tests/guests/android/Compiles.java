
/**
 * Small methods that Android's compiler makes something of. Each is called twice: before {@link #ready} is set and after it,
 * and gives the same.
 */
public class Compiles {
    static volatile int ready;
    int x, y, z; volatile int v; Compiles n; static int sx, sy; static volatile int sv;
    final int f; Compiles() { f = 1; }
    int twice() { int a = x; int b = x; return a * 31 + b; }
    int overStore() { int a = x; y = 5; int b = x; return a * 31 + b; }
    int overOther(Compiles o) { int a = x; o.x = 5; int b = x; return a * 31 + b; }
    int overVolatileLoad() { int a = x; int c = v; int b = x; return a * 31 + b + c; }
    int overVolatileStore() { int a = x; v = 3; int b = x; return a * 31 + b; }
    int stored() { x = 7; return x; }
    void overwritten() { x = 1; x = 2; }
    void overwrittenOver() { x = 1; y = 3; x = 2; }
    void overwrittenVolatile() { x = 1; v = 3; x = 2; }
    void sameStored() { int a = x; y = a; x = a; }
    int spin() { int i = 0; while (x == 0) i++; return i; }
    int spinVolatile() { int i = 0; while (v == 0) i++; return i; }
    void sum(int n) { for (int i = 0; i < n; i++) x += i; }
    void sumArray(int[] a) { for (int i = 0; i < a.length; i++) x += a[i]; }
    void countStore(int n) { for (int i = 0; i < n; i++) y = i; }
    int dead() { int a = x; return 3; }
    int deadVolatile() { int a = v; return 3; }
    void volTwice() { v = 1; v = 2; }
    int volLoads() { return v + v; }
    int loadsOrder(Compiles o) { int a = x; int b = o.y; return a - b * 3; }
    void storesOrder(Compiles o) { x = 1; o.y = 2; z = 3; }
    int sink(boolean b) { int a = x; y = 1; if (b) return a; return 0; }
    static int lock(Object o) { synchronized (o) { sx = 1; } synchronized (o) { return sx; } }
    static int nested(Object o) { synchronized (o) { sx = 1; synchronized (o) { return sy; } } }
    static int local() { Object o = new Object(); synchronized (o) { sx = 1; } return sy; }
    static int fresh() { int[] a = new int[1]; a[0] = 5; return a[0]; }
    static Compiles make() { return new Compiles(); }
    static Compiles makeSet() { Compiles c = new Compiles(); c.x = 4; return c; }
    static Object pair(Object o) { Object[] a = new Object[2]; a[0] = o; return a; }
    static final class P { int a; P(int a) { this.a = a; } }
    static final class Q { final int a; Q(int a) { this.a = a; } }
    static P p; static Q q;
    static void publish() { p = new P(3); }
    static void publishFinal() { q = new Q(3); }
    static int gone() { Q c = new Q(3); return c.a + sx; }
    static int sunk(boolean b) { P c = new P(3); if (b) { p = c; } return sx; }
    long wide(long[] a) { long s = 0; for (int i = 0; i < a.length; i++) s += a[i]; return s; }
    static void copy(int[] a, int[] b, int n) { for (int i = 0; i < n; i++) a[i] = b[i]; }
    static void fill(int[] a) { for (int i = 0; i < a.length; i++) a[i] = 7; }
    static int inl(Compiles c) { return c.twice() + c.twice(); }
    static int ifElse(Compiles c, boolean b) { int r; if (b) { r = c.x; c.y = 1; } else r = 2; return r + c.x; }

    static int twoNew() { P c = new P(1); P d = new P(2); p = c; p = d; return c.a; }
    static int given(Compiles c, int n) { int all = 0; for (int i = 0; i < n; i++) all += c.y; return all; }
    static int meets(Compiles c, boolean b) { if (b) c.x = 1; else c.x = 2; return c.x; }
    static int counts(Compiles c, int n) { for (int i = 0; i < n; i++) c.x++; return c.x; }
    static int[] moves(int[] a) { for (int i = 0; i + 1 < a.length; i++) { a[i] = a[i + 1]; a[i + 1] = i; } return a; }
    static int narrow(Small s, int v) { s.b = (byte) v; s.c = (char) v; return s.b + s.c; }
    static final class Small { byte b; char c; }
    void mixes(int n) { for (int i = 0; i < n; i++) x = y + z + i; }
    static int chain(Compiles c) { Compiles one = c.n; int a = one.x; Compiles two = c.n; two.x = 9; return a + c.n.x; }

    /** What all of them give and leave behind. */
    static String all() {
        StringBuilder out = new StringBuilder();
        Compiles c = new Compiles();
        c.n = new Compiles();
        c.n.x = 6;
        c.x = 3;
        out.append(c.twice()).append(' ').append(c.overStore()).append(' ').append(c.overOther(c)).append(' ');
        out.append(c.overOther(c.n)).append(' ').append(c.overVolatileLoad()).append(' ').append(c.overVolatileStore());
        out.append(' ').append(c.stored()).append(' ');
        c.overwritten();
        c.overwrittenOver();
        c.overwrittenVolatile();
        c.sameStored();
        out.append(c.x).append(' ').append(c.y).append(' ').append(c.spin()).append(' ').append(c.spinVolatile());
        int[] a = {1, 2, 3, 4, 5};
        c.sum(5);
        c.sumArray(a);
        c.countStore(4);
        out.append(' ').append(c.x).append(' ').append(c.y).append(' ').append(c.dead() + c.deadVolatile()).append(' ');
        c.volTwice();
        out.append(c.volLoads()).append(' ').append(c.loadsOrder(c.n)).append(' ');
        c.storesOrder(c.n);
        out.append(c.sink(true)).append(' ').append(c.sink(false)).append(' ').append(c.z).append(' ').append(c.n.y);
        out.append(' ').append(lock(a)).append(' ').append(nested(a)).append(' ').append(local()).append(' ').append(fresh());
        out.append(' ').append(make().f).append(' ').append(makeSet().x).append(' ').append(((Object[]) pair(c))[0] == c);
        publish();
        publishFinal();
        out.append(' ').append(p.a).append(' ').append(q.a).append(' ').append(gone()).append(' ').append(sunk(true));
        out.append(' ').append(p.a).append(' ').append(c.wide(new long[] {1L << 40, 2})).append(' ');
        int[] b = new int[5];
        copy(b, a, 5);
        fill(a);
        out.append(b[4]).append(' ').append(a[4]).append(' ').append(inl(c)).append(' ').append(ifElse(c, true)).append(' ');
        sx = 2;
        out.append(sx).append(' ').append(twoNew()).append(' ').append(p.a).append(' ').append(given(c, 3)).append(' ');
        out.append(meets(c, true)).append(' ').append(meets(c, false)).append(' ').append(counts(c, 4)).append(' ');
        for (int i : moves(b)) out.append(i).append(' ');
        out.append(narrow(new Small(), 0x1fff3)).append(' ').append(chain(c)).append(' ');
        c.mixes(3);
        out.append(c.x).append(' ');
        try {
            given(null, 1);
        } catch (NullPointerException e) {
            out.append("null ");
        }
        sx = sy = 0;
        return out.append(given(null, 0)).toString();
    }

    /** Waits until all is over: with one thread alone nothing could be seen out of order. */
    static synchronized void waits() {
        try {
            while (ready < 2) Compiles.class.wait();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    static synchronized void ends() {
        ready = 2;
        Compiles.class.notifyAll();
    }

    public static void main(String[] args) {
        new Thread(Compiles::waits).start();
        System.out.println(all());
        ready = 1;
        System.out.println(all());
        ends();
    }
}

/** An object or array made and handed over by a plain store. What stands between its zeroing, its constructor's stores and the store of the reference? */
public class Make {
    static final class N { int v; int w; N(int v) { this.v = v; } }
    static final class F { final int v; F(int v) { this.v = v; } }
    static final class E { int v; int w; }
    N n; F f; E e; int[] a; Object[] o; static int sink;
    /** A plain field set by the constructor. */
    static void publish(Make s, int v) { s.n = new N(v); }
    /** A final field set by the constructor. */
    static void publishFinal(Make s, int v) { s.f = new F(v); }
    /** Nothing set: only the default values. */
    static void publishEmpty(Make s) { s.e = new E(); }
    /** An array of defaults. */
    static void publishArray(Make s, int n) { s.a = new int[n]; }
    /** An array made by copying. */
    static void publishClone(Make s, int[] from) { s.a = from.clone(); }
    static void publishCopyOf(Make s, int[] from) { s.a = java.util.Arrays.copyOf(from, 8); }
    /** For comparison: the object doesn't leave the method. */
    static int kept(int v) { N n = new N(v); return n.v + n.w; }
    public static void main(String[] args) { int n = Integer.parseInt(args[0]); int k = 0; Make s = new Make(); int[] from = new int[8];
        for (int i = 0; i < n; i++) { publish(s, i); publishFinal(s, i); publishEmpty(s); publishArray(s, 4 + (i & 3)); publishClone(s, from); publishCopyOf(s, from); k += kept(i) + s.n.v + s.f.v + s.a.length; }
        sink = k; System.out.println("ran " + n); }
}

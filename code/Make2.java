/** A new object whose last store comes late: after a volatile read, after a store to another object, or outside the constructor. */
public class Make2 {
    static final class N { int v; int w; N(int v) { this.v = v; } }
    static final class L { int v; int w; L(Make2 s, int v) { this.v = v; int k = s.vol; this.w = k + 1; } }
    static final class LF { int v; final int w; LF(Make2 s, int v) { this.v = v; int k = s.vol; this.w = k + 1; } }
    static final class NF { final int v; int w; NF(int v) { this.v = v; } }
    LF lf; NF nf;
    /** As publishLate, the late field final. */
    static void publishLateFinal(Make2 s, int v) { s.lf = new LF(s, v); }
    /** A final field set in the constructor, a plain one set after it and after a store elsewhere. */
    static void publishFinalThenOther(Make2 s, int v) { NF n = new NF(v); s.other = v; n.w = 7; s.nf = n; }
    N n; L l; volatile int vol; int other; static int sink; int[][] m;
    /** The second field is set after the constructor, straight away. */
    static void publishSetAfter(Make2 s, int v) { N n = new N(v); n.w = 7; s.n = n; }
    /** The second field is set after a volatile read, inside the constructor. */
    static void publishLate(Make2 s, int v) { s.l = new L(s, v); }
    /** The second field is set after a store to another object. */
    static void publishAfterOther(Make2 s, int v) { N n = new N(v); s.other = v; n.w = 7; s.n = n; }
    /** An array of arrays. */
    static void publishMulti(Make2 s, int a) { s.m = new int[a][3]; }
    public static void main(String[] args) { int n = Integer.parseInt(args[0]); int k = 0; Make2 s = new Make2();
        for (int i = 0; i < n; i++) { publishSetAfter(s, i); publishLate(s, i); publishAfterOther(s, i); publishMulti(s, 2 + (i & 1)); publishLateFinal(s, i); publishFinalThenOther(s, i); k += s.n.w + s.l.w + s.m.length; }
        sink = k; System.out.println("ran " + n); }
}

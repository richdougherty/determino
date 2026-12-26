/** A load of a field that the same thread has just stored, plain and volatile, straight away, behind a branch and behind another load. */
public class OwnStore {
    int a, b, c, d; volatile int v, w;
    static int straight(OwnStore q, int n) { q.v = 102; int r = q.v; return r * 31 + n; }
    static int inArm(OwnStore q, int n) { q.v = 102; int r = n; if ((n & 2) == 0) r = r * 31 + q.v; return r; }
    static int inArm2(OwnStore q, OwnStore p, int n) { int r = n; q.v = 102; if ((n & 2) == 0) { if ((n & 4) == 0) r = r * 31 + q.v; r = r * 31 + p.c; } return r; }
    static int loadBetween(OwnStore q, OwnStore p, int n) { q.v = 102; int r = p.a; return r * 31 + q.v; }
    static int plainAfterVolatile(OwnStore q, int n) { q.a = 7; q.v = 1; return q.a + n; }
    static int plainAfterVolatileArm(OwnStore q, int n) { q.a = 7; q.v = 1; int r = n; if ((n & 2) == 0) r += q.a; return r; }
    public static void main(String[] x) { int n = Integer.parseInt(x[0]), s = 0; OwnStore p = new OwnStore(), q = new OwnStore();
        for (int i = 0; i < n; i++) s += straight(q, i) + inArm(q, i) + inArm2(q, p, i) + loadBetween(q, p, i) + plainAfterVolatile(q, i) + plainAfterVolatileArm(q, i);
        System.out.println(s); }
}

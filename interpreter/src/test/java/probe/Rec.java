package probe;

/** A record's generated equals, hashCode and toString. */
public class Rec {
    record P(int a, long b, String s, double d, boolean z, Object o) {}

    public static Object run() {
        P p = new P(1, 2L << 33, "s", 1.5, true, null);
        P q = new P(1, 2L << 33, "s", 1.5, true, null);
        P r = new P(1, 2L << 33, "t", 1.5, true, null);
        return p + " " + p.equals(q) + p.equals(r) + p.equals("x") + " " + p.hashCode() + " " + (p.hashCode() == q.hashCode());
    }
}

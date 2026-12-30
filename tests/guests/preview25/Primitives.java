import module java.base;
/** Patterns of primitive types (a preview), and what is final in 25: module imports, and code before a constructor's super(). */
class Primitives {
    sealed interface Sh permits Sq, Ci {} record Sq(double s) implements Sh {} record Ci(double r) implements Sh {}
    static String of(int n) { return switch (n) { case 0 -> "zero"; case int i when i > 100 -> "big " + i; case int i -> "int " + i; }; }
    static String b(Object o) { return o instanceof int i ? "i" + i : o instanceof byte b ? "b" + b : "-"; }
    static class P { P(int x) { IO.println("P" + x); } } static class Q extends P { final int y; Q(int v) { if (v < 0) throw new IllegalArgumentException("neg"); y = v; super(v * 2); } }
    void main() {
        IO.println(of(0) + of(5) + of(500) + b(3) + b((byte) 4) + b(""));
        int k = 200; IO.println((k instanceof byte) + " " + (100 instanceof byte) + " " + (16777217 instanceof float));
        long l = 5; IO.println(switch (l) { case 5L -> "five"; default -> "x"; });
        boolean t = true; IO.println(switch (t) { case true -> "T"; case false -> "F"; });
        double d = 2.5; IO.println(switch (d) { case 2.5 -> "half"; case double x -> "" + x; });
        IO.println(new Q(3).y); try { new Q(-1); } catch (IllegalArgumentException e) { IO.println(e.getMessage()); }
        IO.println(List.of(1, 2).stream().gather(Gatherers.windowFixed(2)).toList());
    }
}

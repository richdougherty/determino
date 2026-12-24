package examples.adversarial;
public class FinalFieldPublicationTransitive {
    static final class Inner { final int v; Inner(int v) { this.v = v; } }
    static final class Msg { final Inner in; Msg(int v) { in = new Inner(v); } }
    static Msg m; static int r1, r2;
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { Msg p = m; int seen = p == null ? -1 : p.in.v; r1 = p == null ? 0 : 1; r2 = seen; });
        t.start(); m = new Msg(42); t.join();
        System.out.println(r1 + " " + r2);
    }
}

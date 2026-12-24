package examples.adversarial;
public class FinalFieldPublication {
    static final class Msg { final int v; Msg(int v) { this.v = v; } }
    static Msg m; static int r1, r2;
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { Msg p = m; int seen = p == null ? -1 : p.v; r1 = p == null ? 0 : 1; r2 = seen; });
        t.start(); m = new Msg(42); t.join();
        System.out.println(r1 + " " + r2);
    }
}

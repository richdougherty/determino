package examples.adversarial;
public class FinalFieldEscapedThis {
    static final class Msg { final int v; Msg() { m = this; v = 42; } }
    static Msg m; static int r1, r2;
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { Msg p = m; int seen = p == null ? -1 : p.v; r1 = p == null ? 0 : 1; r2 = seen; });
        t.start(); new Msg(); t.join();
        System.out.println(r1 + " " + r2);
    }
}

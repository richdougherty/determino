package examples.adversarial;
public class IndependentReadsIndependentWrites {
    static int x, y; static int r1, r2, r3, r4;
    public static void main(String[] a) throws Exception {
        Thread w1 = new Thread(() -> x = 1);
        Thread w2 = new Thread(() -> y = 1);
        Thread r1t = new Thread(() -> { int p = x; int q = y; r1 = p; r2 = q; });
        Thread r2t = new Thread(() -> { int c = y; int d = x; r3 = c; r4 = d; });
        w1.start(); w2.start(); r1t.start(); r2t.start();
        w1.join(); w2.join(); r1t.join(); r2t.join();
        System.out.println(r1 + " " + r2 + " " + r3 + " " + r4);
    }
}

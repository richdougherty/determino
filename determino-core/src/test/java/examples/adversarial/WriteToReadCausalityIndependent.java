package examples.adversarial;
// WRC with the middle write NOT dependent on its read: allowed on ARMv8 too
public class WriteToReadCausalityIndependent {
    static int x, y; static int r1, r2, r3;
    public static void main(String[] a) throws Exception {
        Thread t1 = new Thread(() -> { int p = x; y = 1; r1 = p; });
        Thread t2 = new Thread(() -> { int q = y; int s = x; r2 = q; r3 = s; });
        t1.start(); t2.start(); x = 1; t1.join(); t2.join();
        System.out.println(r1 + " " + r2 + " " + r3);
    }
}

package examples.adversarial;
public class WriteToReadCausality {
    static int x, y; static int r1, r2, r3;
    public static void main(String[] a) throws Exception {
        Thread t1 = new Thread(() -> { int p = x; if (p == 1) y = 1; r1 = p; });
        Thread t2 = new Thread(() -> { int b = y; int c = x; r2 = b; r3 = c; });
        t1.start(); t2.start(); x = 1; t1.join(); t2.join();
        System.out.println(r1 + " " + r2 + " " + r3);
    }
}

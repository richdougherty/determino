package examples.adversarial;
public class MessagePassingVolatile {
    static int x; static volatile int f;
    static int r1, r2;
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { int r = f; int v = x; r1 = r; r2 = v; });
        t.start(); x = 1; f = 1; t.join();
        System.out.println(r1 + " " + r2);
    }
}

package examples.adversarial;
public class StoreBufferingVolatile {
    static volatile int x, y; static int r1, r2;
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { y = 1; r1 = x; });
        t.start(); x = 1; r2 = y; t.join();
        System.out.println(r1 + " " + r2);
    }
}

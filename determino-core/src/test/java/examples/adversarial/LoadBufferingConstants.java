package examples.adversarial;
public class LoadBufferingConstants {
    static int x, y; static int r1, r2;
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { int r = y; x = 1; r2 = r; });
        t.start(); int r = x; y = 1; r1 = r; t.join();
        System.out.println(r1 + " " + r2);
    }
}

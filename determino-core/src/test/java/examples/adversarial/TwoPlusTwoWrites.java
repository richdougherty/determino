package examples.adversarial;
public class TwoPlusTwoWrites {
    static int x, y;
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { y = 1; x = 2; });
        t.start(); x = 1; y = 2; t.join();
        System.out.println(x + " " + y);
    }
}

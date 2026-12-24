package examples.adversarial;
public class VolatileIncrementLost {
    static volatile int c; static int r1, r2;
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { c++; c++; });
        t.start(); c++; c++; t.join();
        System.out.println("" + c);
    }
}

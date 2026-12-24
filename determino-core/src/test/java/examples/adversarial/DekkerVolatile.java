package examples.adversarial;
public class DekkerVolatile {
    static volatile boolean f0, f1; static int inCS;
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { f1 = true; if (!f0) inCS++; });
        t.start(); f0 = true; if (!f1) inCS++; t.join();
        System.out.println("" + inCS);
    }
}

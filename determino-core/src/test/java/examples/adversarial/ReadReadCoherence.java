package examples.adversarial;
public class ReadReadCoherence {
    static int x; static int r1, r2;
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { r1 = x; r2 = x; });
        t.start(); x = 1; x = 2; t.join();
        System.out.println(r1 + " " + r2);
    }
}

package examples.adversarial;
// Two threads, two variables, each write computed from the other thread's read: 1 1 needs a causal cycle.
public class LoadBufferingComputed {
    static int x, y; static int r1, r2;
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { int r = x; y = r + 1; r2 = r; });
        t.start(); int r = y; x = r + 1; r1 = r; t.join();
        System.out.println(r1 + " " + r2);
    }
}

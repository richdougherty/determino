package examples.adversarial;
// store-store reordering seen by a reader: (1,0) forbidden under TSO and SC, allowed under ARM and the JMM
public class StoreStoreBeforeReader {
    static int x, y; static int r1, r2;
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { int p = y; int q = x; r1 = p; r2 = q; });
        t.start(); x = 1; y = 1; t.join();
        System.out.println(r1 + " " + r2);
    }
}

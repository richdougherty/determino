package examples.adversarial;
// a read must not see a write that is later in its own thread's program order
public class ReadBeforeOwnWrite {
    static int x; static int r1;
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { int p = x; r1 = p; x = 2; });
        t.start(); x = 1; t.join();
        System.out.println("" + r1);
    }
}

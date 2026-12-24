package examples.adversarial;
public class LongWordWhole {
    static long v = -1L; static long r1;
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { long x = v; r1 = x; });
        t.start(); v = 0x0000_0000_FFFF_FFFFL; v = -1L; t.join();
        System.out.println(Long.toHexString(r1));
    }
}

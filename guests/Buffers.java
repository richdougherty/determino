/** Each of two threads writes its field and reads the other's: 0,0 needs both stores to wait. */
public class Buffers {
    static int x, y;
    static volatile int ra, rb;

    public static void main(String[] args) throws Exception {
        Thread a = new Thread(() -> {
            x = 1;
            ra = y;
        });
        Thread b = new Thread(() -> {
            y = 1;
            rb = x;
        });
        a.start();
        b.start();
        a.join();
        b.join();
        System.out.println(ra + "," + rb);
    }
}

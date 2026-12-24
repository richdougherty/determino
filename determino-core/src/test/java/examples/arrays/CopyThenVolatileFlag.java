package examples.arrays;

/** {@link CopyThenFlag} with a volatile flag: the copy happens-before the reader's reads. */
public class CopyThenVolatileFlag {
    static final byte[] buf = new byte[2];
    static volatile boolean ready;

    public static void main(String[] args) throws InterruptedException {
        Thread writer = new Thread(() -> {
            System.arraycopy(new byte[] {1, 2}, 0, buf, 0, 2);
            ready = true;
        });
        writer.start();
        while (!ready) {
            Thread.onSpinWait();
        }
        System.out.println(buf[0] + " " + buf[1]);
        writer.join();
    }
}

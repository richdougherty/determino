package examples.arrays;

/**
 * A buffer filled by {@code System.arraycopy}, then published through a plain flag. The copy's
 * writes are plain element writes, ordered with nothing: the reader may see the flag and none,
 * some or all of the copied bytes. (The sandbox had fenced every arraycopy, which hid this.)
 */
public class CopyThenFlag {
    static final byte[] buf = new byte[2];
    static boolean ready;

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

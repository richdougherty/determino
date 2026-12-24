package examples.arrays;

/**
 * A snapshot taken with {@code System.arraycopy} while another thread overwrites the array with
 * one: neither copy is atomic, so even under sequential consistency the snapshot can be half old,
 * half new ("1 0" when the writer is part-way, "0 1" never in this direction... unless stale).
 */
public class TornSnapshot {
    static final int[] shared = new int[2];

    public static void main(String[] args) throws InterruptedException {
        Thread writer = new Thread(() -> System.arraycopy(new int[] {1, 1}, 0, shared, 0, 2));
        writer.start();
        int[] snap = new int[2];
        System.arraycopy(shared, 0, snap, 0, 2);
        writer.join();
        System.out.println(snap[0] + " " + snap[1]);
    }
}

import java.lang.foreign.Arena;
import java.nio.ByteBuffer;

/** One thread reads a buffer again and again while another closes the arena whose memory it is. */
public class ClosesBuffer {
    static String a, b;

    static int read(ByteBuffer b, int times) {
        int sum = 0;
        for (int i = 0; i < times; i++) {
            sum += b.getInt(0);
        }
        return sum;
    }

    public static void main(String[] args) throws Exception {
        Arena arena = Arena.ofShared();
        ByteBuffer buffer = arena.allocate(8).asByteBuffer();
        buffer.putInt(0, 1);
        read(buffer, 1);
        Arena other = Arena.ofShared();
        other.close();
        Thread reads = new Thread(() -> {
            try {
                a = "read " + read(buffer, 3);
            } catch (IllegalStateException e) {
                a = e.getMessage();
            }
        });
        Thread closes = new Thread(() -> {
            try {
                arena.close();
                b = "closed";
            } catch (IllegalStateException e) {
                b = e.getMessage();
            }
        });
        reads.start();
        closes.start();
        reads.join();
        closes.join();
        System.out.println(a + " | " + b);
    }
}

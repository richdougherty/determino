import java.nio.ByteBuffer;
import java.util.zip.Adler32;
import java.util.zip.CRC32;
import java.util.zip.CRC32C;
import java.util.zip.Checksum;

/** The sums of java.util.zip at many lengths and places; and with an argument, one of bytes that another thread writes. */
public class Sums {
    static final byte[] SHARED = new byte[700];

    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            meanwhile(args[0], Integer.parseInt(args[1]), Integer.parseInt(args[2]));
            return;
        }
        byte[] all = new byte[8300];
        for (int i = 0; i < all.length; i++) {
            all[i] = (byte) (i * 31 + i / 7);
        }
        ByteBuffer direct = ByteBuffer.allocateDirect(all.length).put(all);
        for (String kind : new String[] {"CRC32", "CRC32C", "Adler32"}) {
            Checksum sum = of(kind);
            for (int length : new int[] {0, 1, 7, 8, 9, 215, 216, 217, 1776, 6144, 8200}) {
                for (int from : new int[] {0, 3, 8}) {
                    // One goes on from the other.
                    sum.update(all, from, length);
                    long first = sum.getValue();
                    sum.update(direct.limit(from + length).position(from));
                    System.out.println(kind + " " + length + " from " + from + ": " + first + " " + sum.getValue());
                }
            }
            sum.reset();
            for (int[] wrong : new int[][] {{-1, 1}, {0, -1}, {8300, 1}, {1, 8300}}) {
                try {
                    sum.update(all, wrong[0], wrong[1]);
                } catch (ArrayIndexOutOfBoundsException e) {
                    System.out.println(kind + " " + e.getMessage() + " " + sum.getValue());
                }
            }
        }
    }

    static Checksum of(String kind) {
        return kind.equals("CRC32") ? new CRC32() : kind.equals("CRC32C") ? new CRC32C() : new Adler32();
    }

    /** Another thread stores 1 at one place and then 2 at another. Which of them has the sum? */
    static void meanwhile(String kind, int one, int other) throws Exception {
        Checksum sum = of(kind);
        Thread t = new Thread(() -> {
            SHARED[one] = 1;
            SHARED[other] = 2;
        });
        t.start();
        sum.update(SHARED, 0, SHARED.length);
        long seen = sum.getValue();
        t.join();
        for (int first = 0; first < 2; first++) {
            for (int last = 0; last < 3; last += 2) {
                byte[] b = new byte[SHARED.length];
                b[one] = (byte) first;
                b[other] = (byte) last;
                Checksum again = of(kind);
                again.update(b);
                if (again.getValue() == seen) {
                    System.out.println("saw " + first + " and " + last);
                }
            }
        }
    }
}

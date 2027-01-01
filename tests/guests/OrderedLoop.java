import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicInteger;
import java.nio.ByteBuffer;

/** A volatile load, the loads and stores of Unsafe, those of a text that becomes characters and back, and of a digest. */
public class OrderedLoop {
    static volatile int seen = 3;

    public static void main(String[] args) throws Exception {
        var bytes = ByteBuffer.allocateDirect(16);
        var released = new AtomicInteger();
        var digest = MessageDigest.getInstance("SHA-256");
        int n = 0;
        for (int round = 0; round < 3; round++) {
            for (int i = 0; i < 400; i++) n += seen;
            for (int i = 0; i < 400; i++) n += bytes.putInt(4, n).getInt(4) & 7;
            for (int i = 0; i < 400; i++) { released.setRelease(n); n += released.getAcquire() & 3; }
            for (int i = 0; i < 20; i++) n += new String("a longer text than that".toCharArray()).length();
            n += digest.digest(new byte[500])[0];
        }
        System.out.println(n);
    }
}

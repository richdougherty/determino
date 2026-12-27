import java.security.MessageDigest;

/** One hashes a block while another stores two of its bytes. */
public class Hashed {
    static final byte[] BLOCK = new byte[64];

    public static void main(String[] args) throws Exception {
        MessageDigest d = MessageDigest.getInstance(args.length > 0 ? args[0] : "SHA-256");
        Thread t = new Thread(() -> {
            BLOCK[0] = 1;
            BLOCK[63] = 2;
        });
        t.start();
        d.update(BLOCK);
        t.join();
        byte[] seen = d.digest();
        for (int first = 0; first < 2; first++) {
            for (int last = 0; last < 3; last += 2) {
                byte[] block = new byte[64];
                block[0] = (byte) first;
                block[63] = (byte) last;
                if (MessageDigest.isEqual(seen, d.digest(block))) {
                    System.out.println("saw " + first + " and " + last);
                }
            }
        }
    }
}

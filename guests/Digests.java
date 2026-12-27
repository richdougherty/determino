import java.security.DigestException;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Digests of all lengths around a block's end, from several places in an array and in pieces, and what is wrong. */
public class Digests {
    static final String[] ALL = {"MD5", "SHA-1", "SHA-224", "SHA-256", "SHA-384", "SHA-512", "SHA-512/224", "SHA-512/256", "SHA3-224", "SHA3-256", "SHA3-384", "SHA3-512"};
    static final int[] LENGTHS = {0, 1, 55, 56, 57, 63, 64, 65, 71, 72, 103, 104, 111, 112, 113, 119, 120, 127, 128, 129, 135, 136, 143, 144, 191, 192, 193, 255, 256, 257};

    public static void main(String[] args) throws Exception {
        byte[] bytes = new byte[300];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) (i * 151 + (i >> 3));
        }
        for (String name : ALL) {
            MessageDigest d = MessageDigest.getInstance(name);
            for (int length : LENGTHS) {
                MessageDigest all = MessageDigest.getInstance(name);
                for (int from : new int[] {0, 1, 7, 43}) {
                    d.update(bytes, from, length);
                    all.update(d.digest());
                }
                System.out.println(name + " " + length + " " + hex(all.digest()));
            }
            // A copy in the middle of a block goes on by itself.
            d.update(bytes, 0, 200);
            MessageDigest copy = (MessageDigest) d.clone();
            for (int i = 200; i < 300; i += 25) {
                d.update(bytes, i, 25);
            }
            copy.update((byte) 1);
            System.out.println(hex(d.digest()) + " " + hex(copy.digest()));
            wrong(d, bytes);
            System.out.println(hex(d.digest(bytes)));
        }
    }

    static void wrong(MessageDigest d, byte[] bytes) throws Exception {
        int[][] places = {{-1, 64}, {237, 64}, {301, 0}, {0, -1}, {Integer.MAX_VALUE, 128}};
        for (int[] p : places) {
            try {
                d.update(bytes, p[0], p[1]);
                System.out.println("taken");
            } catch (RuntimeException e) {
                System.out.println(e);
            }
        }
        d.update(bytes, 0, 130);
        byte[] small = new byte[d.getDigestLength()];
        try {
            d.digest(small, 1, small.length - 1);
        } catch (DigestException e) {
            System.out.println(e + " " + hex(small));
        }
    }

    static String hex(byte[] b) {
        return HexFormat.of().formatHex(b);
    }
}

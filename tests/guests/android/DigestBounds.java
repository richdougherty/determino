import java.security.MessageDigest;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Places outside an array, given to a digest and to a code with a key: some are refused in Java, the others by the library. */
public class DigestBounds {
    interface Adds {
        void add(byte[] bytes, int from, int count);
    }

    static void all(String name, Adds adds) {
        byte[] bytes = new byte[300];
        int[][] places = {{-1, 64}, {237, 64}, {301, 0}, {0, -1}, {300, 0}, {Integer.MAX_VALUE, 128}, {0, 300}};
        for (int[] p : places) {
            try {
                adds.add(bytes, p[0], p[1]);
                System.out.println(name + " " + p[0] + " " + p[1] + ": taken");
            } catch (RuntimeException e) {
                System.out.println(name + " " + p[0] + " " + p[1] + ": " + e);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        all("digest", digest::update);
        System.out.println(java.util.Arrays.hashCode(digest.digest()));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(new byte[] {1, 2, 3}, "HmacSHA256"));
        all("mac", mac::update);
        System.out.println(java.util.Arrays.hashCode(mac.doFinal()));
        System.exit(0);
    }
}

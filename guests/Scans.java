import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.locks.LockSupport;

/**
 * Hash codes, equal strings and what is where in them, at many lengths and places. With "beside" there is another thread, that does nothing.
 * With "meanwhile" it is a hash code of an array that another thread writes.
 */
public class Scans {
    static final int[] SHARED = new int[8];

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("meanwhile")) {
            meanwhile();
            return;
        }
        if (args.length > 0) {
            Thread t = new Thread(LockSupport::park);
            t.setDaemon(true);
            t.start();
        }
        for (int length : new int[] {0, 1, 2, 3, 7, 8, 31, 32, 33, 70}) {
            byte[] bytes = new byte[length];
            char[] chars = new char[length];
            short[] shorts = new short[length];
            int[] ints = new int[length];
            for (int i = 0; i < length; i++) {
                bytes[i] = (byte) (i * 37 + 100);
                chars[i] = (char) (i * 7919 + 60_000);
                shorts[i] = (short) (i * 7919 + 30_000);
                ints[i] = i * 123_456_789 - 5;
            }
            System.out.println(length + ": " + Arrays.hashCode(bytes) + " " + Arrays.hashCode(chars) + " "
                    + Arrays.hashCode(shorts) + " " + Arrays.hashCode(ints) + " "
                    + new String(bytes, StandardCharsets.ISO_8859_1).hashCode() + " " + new String(chars).hashCode());
        }
        String text = "abracadabra, said the cat; abracadab and no more \u00e9\u00ff";
        StringBuilder found = new StringBuilder();
        for (String s : new String[] {"a", "ab", "cad", "abracadabra", "abracadab ", "more \u00e9\u00ff", "\u00ff", "x", "ax", "", text, text + "!"}) {
            for (int from : new int[] {-1, 0, 1, 4, 27, text.length() - 1, text.length(), 99}) {
                found.append(text.indexOf(s, from)).append(' ');
            }
            if (s.length() == 1) {
                found.append("| ").append(text.indexOf(s.charAt(0))).append(' ').append(text.indexOf(s.charAt(0), 11)).append(' ');
            }
            System.out.println(found);
            found.setLength(0);
        }
        System.out.println(text.indexOf(0x1_0061) + " " + text.indexOf(-1) + " " + text.indexOf(0x161));
        // Equal, or not in one place.
        for (int length : new int[] {0, 1, 8, 40}) {
            StringBuilder same = new StringBuilder();
            for (int i = -1; i < length; i++) {
                byte[] one = new byte[length], other = new byte[length];
                Arrays.fill(one, (byte) 'z');
                Arrays.fill(other, (byte) 'z');
                if (i >= 0) {
                    other[i] = (byte) 0xe9;
                }
                String a = new String(one, StandardCharsets.UTF_8), b = new String(other, StandardCharsets.UTF_8);
                String c = new String(other, StandardCharsets.ISO_8859_1);
                same.append(a.equals(b) ? '=' : '.').append(a.equals(c) ? '=' : '.').append(c.equals(new String(c.toCharArray())) ? '=' : '.');
            }
            System.out.println(same + " " + "z".equals("zz"));
        }
    }

    /** Another thread stores 1 at the start and then 2 at the end. Which of them has the hash code? */
    static void meanwhile() throws Exception {
        Thread t = new Thread(() -> {
            SHARED[0] = 1;
            SHARED[7] = 2;
        });
        t.start();
        int seen = Arrays.hashCode(SHARED);
        t.join();
        for (int first = 0; first < 2; first++) {
            for (int last = 0; last < 3; last += 2) {
                if (Arrays.hashCode(new int[] {first, 0, 0, 0, 0, 0, 0, last}) == seen) {
                    System.out.println("saw " + first + " and " + last);
                }
            }
        }
    }
}

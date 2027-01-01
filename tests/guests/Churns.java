import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

/** Makes many times more than it keeps, of all sizes, and looks at all that it keeps again and again. */
public class Churns {
    record Kept(int n, long[] body, String text) {
        static Kept of(int n) {
            long[] body = new long[n % 700];
            for (int i = 0; i < body.length; i += 97) {
                body[i] = n;
            }
            return new Kept(n, body, "kept " + n);
        }

        void check() {
            for (int i = 0; i < body.length; i++) {
                if (body[i] != (i % 97 == 0 ? n : 0)) {
                    throw new AssertionError(n + ": " + body[i] + " at " + i);
                }
            }
            if (!text.equals("kept " + n)) {
                throw new AssertionError(text);
            }
        }
    }

    public static void main(String[] args) {
        ArrayDeque<Kept> last = new ArrayDeque<>();
        Map<Integer, Kept> some = new HashMap<>();
        Map<Object, Integer> hashes = new IdentityHashMap<>();
        ByteBuffer outside = ByteBuffer.allocateDirect(1000).putInt(0, -1);
        long made = 0;
        for (int n = 0; n < 3000; n++) {
            Kept kept = Kept.of(n);
            last.add(kept);
            if (n % 100 == 0) {
                some.put(n, kept);
                hashes.put(kept, System.identityHashCode(kept));
                if (outside.getInt(0) != n / 100 - 1 || outside.getInt(500) != 0) {
                    throw new AssertionError("outside the heap: " + outside.getInt(0) + " " + outside.getInt(500));
                }
                outside = ByteBuffer.allocateDirect(70_000).putInt(0, n / 100);
            }
            if (last.size() > 50) {
                last.remove().check();
            }
            byte[] large = new byte[100_000 + n];
            for (int i = 0; i < large.length; i += 20_000) {
                if (large[i] != 0) {
                    throw new AssertionError("a new array has " + large[i]);
                }
                large[i] = 1;
            }
            made += large.length;
        }
        last.forEach(Kept::check);
        some.values().forEach(Kept::check);
        hashes.forEach((o, hash) -> {
            if (System.identityHashCode(o) != hash) {
                throw new AssertionError("another hash");
            }
        });
        System.out.println(made / 1_000_000 + " MB made, " + some.size() + " and " + last.size() + " kept");
    }
}

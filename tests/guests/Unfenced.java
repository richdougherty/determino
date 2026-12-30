import java.lang.ref.Cleaner;
import java.lang.ref.Reference;
import java.lang.reflect.Field;
import sun.misc.Unsafe;

/** A block that a Cleaner frees with its owner, read by the owner's methods: is the owner still there? */
public class Unfenced {
    static final Unsafe U = unsafe();
    static final Cleaner CLEANER = Cleaner.create();
    static int count;

    static Unsafe unsafe() {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (Unsafe) f.get(null);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    record Free(long address) implements Runnable {
        public void run() {
            U.freeMemory(address);
        }
    }

    static final class Page {
        final long address = U.allocateMemory(32);

        Page() {
            U.setMemory(address, 32, (byte) 0);
            CLEANER.register(this, new Free(address));
        }

        /** Nothing can stop compiled code between the two reads. */
        long direct() {
            return U.getLong(address);
        }

        long afterCall() {
            long at = address;
            other();
            return U.getLong(at);
        }

        long inLoop() {
            long at = address, sum = 0;
            for (int i = 0; i < 4; i++) {
                sum += U.getLong(at + 8 * i);
            }
            return sum;
        }

        long fenced() {
            try {
                long at = address;
                other();
                return U.getLong(at);
            } finally {
                Reference.reachabilityFence(this);
            }
        }

        /** The caller's local is read again: that keeps it. */
        long used() {
            return afterCall();
        }
    }

    static void other() {
        count++;
    }

    public static void main(String[] words) {
        // Whatever these methods name has been linked.
        Page first = new Page();
        long sum = first.direct() + first.afterCall() + first.inLoop() + first.fenced();
        Reference.reachabilityFence(first);
        first = null;
        run(words[0]);
        System.out.println("done " + sum);
    }

    static void run(String way) {
        switch (way) {
            case "direct" -> new Page().direct();
            case "afterCall" -> new Page().afterCall();
            case "inLoop" -> new Page().inLoop();
            case "fenced" -> new Page().fenced();
            case "used" -> {
                Page p = new Page();
                p.used();
                System.out.println(p.address != 0);
            }
            default -> throw new IllegalArgumentException(way);
        }
    }
}

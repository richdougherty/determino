import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** One thread stores -1 where 0 was, and another loads it once: a long in one of several ways, or two ints. */
public class TwoWords {
    static final long[] array = new long[1];
    static final VarHandle ALL;
    static long all;
    static volatile long whole;
    static double number;
    static int low, high;
    static String seen;
    static boolean past;
    long field;

    static {
        try {
            ALL = MethodHandles.lookup().findStaticVarHandle(TwoWords.class, "all", long.class);
        } catch (ReflectiveOperationException e) {
            throw new Error(e);
        }
    }

    public static void main(String[] args) throws InterruptedException {
        TwoWords object = new TwoWords();
        // Each access is linked here, before the threads come to it.
        object.store(args[0], 0);
        object.load(args[0]);
        Thread stores = new Thread(() -> {
            object.store(args[0], -1);
            past = true;
        });
        Thread loads = new Thread(() -> {
            long all = object.load(args[0]);
            past = true;
            seen = Long.toHexString(all);
        });
        stores.start();
        loads.start();
        stores.join();
        loads.join();
        System.out.println(seen);
    }

    void store(String how, long value) {
        switch (how) {
            case "static" -> all = value;
            case "field" -> field = value;
            case "element" -> array[0] = value;
            case "double" -> number = Double.longBitsToDouble(value);
            case "volatile" -> whole = value;
            case "opaque" -> ALL.setOpaque(value);
            case "half volatile" -> ALL.set(value);
            case "copied" -> {
                all = value;
                field = all;
            }
            case "ints" -> {
                low = (int) value;
                high = (int) (value >> 32);
            }
        }
    }

    long load(String how) {
        return switch (how) {
            case "static" -> all;
            case "field", "copied" -> field;
            case "element" -> array[0];
            case "double" -> Double.doubleToRawLongBits(number);
            case "volatile" -> whole;
            case "opaque" -> (long) ALL.getOpaque();
            case "half volatile" -> (long) ALL.getVolatile();
            default -> low & 0xffffffffL | (long) high << 32;
        };
    }
}

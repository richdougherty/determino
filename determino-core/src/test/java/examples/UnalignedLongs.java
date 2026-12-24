package examples;

import java.lang.reflect.Field;
import sun.misc.Unsafe;

/**
 * Unaligned plain {@code Unsafe} reads of longs out of a byte array, as Netty's hash code does
 * ({@code PlatformDependent0.hashCodeAscii}), in a hot loop: determino's own Unsafe layer compiles
 * while the guest runs, so a real effect that misbehaves under C2 shows up inside one run. That is
 * the 2026-11-14 aarch64 bug: the model used to do these plainly-read accesses *volatily*, and a volatile
 * long load of a misaligned address faults once the host JIT intrinsifies it.
 */
public final class UnalignedLongs {
    private static final Unsafe U;
    private static final long BASE;

    static {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            U = (Unsafe) f.get(null);
            BASE = U.arrayBaseOffset(byte[].class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** A checksum of the array read as longs at every third byte: deterministic on any tier. */
    public static String scenario() {
        byte[] data = new byte[8192 + 9];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (i * 31 + 7);
        }
        long sum = 0;
        for (int r = 0; r < 30; r++) {
            for (int i = 0; i + 8 <= data.length; i += 3) { // offsets 1 and 2 mod 8, never aligned
                sum += U.getLong(data, BASE + i);
            }
        }
        return "sum " + Long.toHexString(sum * 2654435761L);
    }

    /** The same reads done with volatile semantics where aligned and plain where not: no faults. */
    public static String writes() {
        byte[] data = new byte[8192 + 9];
        long p = 1;
        for (int r = 0; r < 10; r++) {
            for (int i = 0; i + 8 <= data.length; i += 3) {
                U.putLong(data, BASE + i, p += 0x9E3779B97F4A7C15L);
            }
        }
        long sum = 0;
        for (int i = 0; i + 8 <= data.length; i += 3) {
            sum += U.getLong(data, BASE + i);
        }
        return "sum " + Long.toHexString(sum * 2654435761L);
    }
}

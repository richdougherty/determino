package examples.arrays;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.agrona.UnsafeApi;

/**
 * Litmus tests through array elements reached by {@code Unsafe}: {@code sun.misc.Unsafe}, and
 * {@code jdk.internal.misc.Unsafe} through Agrona's {@code UnsafeApi} facade, in each mode, mixed with plain
 * {@code xALOAD}/{@code xASTORE} and element VarHandles on the same elements. Each returns its outcome.
 */
public class UnsafeArrays {
    static final sun.misc.Unsafe U;
    static final long LONGS;
    static final long INTS;
    static final long BYTES;
    static final long REFS;
    /** An offset into a {@code byte[]} that is 8-byte aligned in memory, 8 or more bytes in. */
    static final long A8;
    static final VarHandle LONG_ELEMENT = MethodHandles.arrayElementVarHandle(long[].class);

    static {
        try {
            Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            U = (sun.misc.Unsafe) f.get(null);
            LONGS = U.arrayBaseOffset(long[].class);
            INTS = U.arrayBaseOffset(int[].class);
            BYTES = U.arrayBaseOffset(byte[].class);
            REFS = U.arrayBaseOffset(Object[].class);
            A8 = BYTES + 8 + (8 - BYTES % 8) % 8;
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * Message passing: the data is three {@code int[]} elements, written by a plain {@code Unsafe.putInt} and read by
     * a plain {@code iaload}, written by an {@code iastore} and read by a plain {@code Unsafe.getInt}, written and
     * read by the instructions; the flag is written and read as {@code how} says. Prints "flag data data data". A 1
     * then a 0 is forbidden for every way but {@code plain} and {@code opaque}, under every model; for those two it
     * is allowed under the JMM and ARM (and their HotSpot forms), forbidden under SC and TSO.
     */
    public static String mp(String how) throws InterruptedException {
        int[] data = new int[3];
        long[] flag = new long[1];
        byte[] wide = new byte[24];
        long[] r = new long[4];
        Thread w = new Thread(() -> {
            U.putInt(data, INTS, 1);
            data[1] = 1;
            data[2] = 1;
            switch (how) {
                case "plain" -> U.putLong(flag, LONGS, 1);
                case "opaque" -> UnsafeApi.putLongOpaque(flag, LONGS, 1);
                case "ordered" -> U.putOrderedLong(flag, LONGS, 1);
                case "release" -> UnsafeApi.putLongRelease(flag, LONGS, 1);
                case "volatile" -> U.putLongVolatile(flag, LONGS, 1);
                case "cas" -> U.compareAndSwapLong(flag, LONGS, 0, 1);
                case "getAndSet" -> U.getAndSetLong(flag, LONGS, 1);
                case "getAndAdd" -> U.getAndAddLong(flag, LONGS, 1);
                case "vhRelease", "vhAcquire" -> LONG_ELEMENT.setRelease(flag, 0, 1L);
                case "unsafeToVh" -> U.putOrderedLong(flag, LONGS, 1);
                case "wideOrdered" -> U.putOrderedLong(wide, A8, 1);
                case "wideRelease" -> UnsafeApi.putLongRelease(wide, A8, 1);
                case "wideCas" -> UnsafeApi.compareAndSetLong(wide, A8, 0, 1);
                default -> throw new IllegalArgumentException(how);
            }
        });
        w.start();
        r[0] = switch (how) {
            case "plain" -> U.getLong(flag, LONGS);
            case "opaque" -> UnsafeApi.getLongOpaque(flag, LONGS);
            case "release" -> UnsafeApi.getLongAcquire(flag, LONGS);
            case "vhAcquire" -> (long) LONG_ELEMENT.getAcquire(flag, 0);
            case "unsafeToVh" -> (long) LONG_ELEMENT.getVolatile(flag, 0);
            case "wideOrdered", "wideCas" -> U.getLongVolatile(wide, A8);
            case "wideRelease" -> UnsafeApi.getLongAcquire(wide, A8);
            default -> U.getLongVolatile(flag, LONGS); // ordered, volatile, the atomics, vhRelease
        };
        r[1] = data[0];
        r[2] = U.getInt(data, INTS + 4);
        r[3] = data[2];
        w.join();
        return r[0] + " " + r[1] + " " + r[2] + " " + r[3];
    }

    /**
     * Read-read coherence on one {@code long[]} element: one thread writes 1 as {@code how}'s first part says
     * ({@code unsafe}, {@code plain}, {@code vh}), another reads it twice as the second and third say ({@code unsafe},
     * {@code plain}, {@code vh}, {@code opaque}). Prints "first second"; {@code 1 0} is forbidden everywhere.
     */
    public static String corr(String how) throws InterruptedException {
        String[] parts = how.split(":");
        long[] a = new long[1];
        Thread w = new Thread(() -> {
            switch (parts[0]) {
                case "unsafe" -> U.putLong(a, LONGS, 1);
                case "plain" -> a[0] = 1;
                case "vh" -> LONG_ELEMENT.set(a, 0, 1L);
                default -> throw new IllegalArgumentException(how);
            }
        });
        w.start();
        long first = read(parts[1], a);
        long second = read(parts[2], a);
        w.join();
        return first + " " + second;
    }

    private static long read(String how, long[] a) {
        return switch (how) {
            case "unsafe" -> U.getLong(a, LONGS);
            case "plain" -> a[0];
            case "vh" -> (long) LONG_ELEMENT.get(a, 0);
            case "opaque" -> UnsafeApi.getLongOpaque(a, LONGS);
            default -> throw new IllegalArgumentException(how);
        };
    }

    /**
     * An element read through {@code Unsafe} as one thing and written as another, on one thread: the bytes as the
     * machine has them. Prints "ok", or what differed.
     */
    public static String values() {
        StringBuilder bad = new StringBuilder();
        boolean little = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
        // Another type of the element's width.
        int[] ints = new int[4];
        U.putFloat(ints, INTS + 4, 1.5f);
        check(bad, "putFloat into an int[]", ints[1], Float.floatToRawIntBits(1.5f));
        ints[2] = Float.floatToRawIntBits(-2.25f);
        check(bad, "getFloat of an int[]", U.getFloat(ints, INTS + 8), -2.25f);
        // Part of an element; across two.
        long[] longs = {0x0807060504030201L, 0};
        check(bad, "getByte in a long[]", U.getByte(longs, LONGS + 1), (byte) (little ? 2 : 7));
        U.putByte(longs, LONGS + 1, (byte) 0x70);
        check(bad, "putByte in a long[]", longs[0], little ? 0x0807060504037001L : 0x0807060504030201L & ~(0xffL << 48) | 0x70L << 48);
        ints[0] = 0x11223344;
        ints[1] = 0x55667788;
        int across = U.getInt(ints, INTS + 2);
        check(bad, "getInt across two ints", across, little ? 0x77881122 : 0x33445566);
        U.putShort(ints, INTS + 3, (short) 0x0102);
        check(bad, "putShort across two ints", ints[0] + " " + ints[1],
                little ? 0x02223344 + " " + 0x55667701 : 0x11223301 + " " + 0x02667788);
        // Wide, aligned to its width, in a byte[]: plain, and an atomic.
        byte[] bytes = new byte[32];
        U.putLong(bytes, A8, 0x0102030405060708L);
        check(bad, "getLong in a byte[]", ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder()).getLong((int) (A8 - BYTES)), 0x0102030405060708L);
        check(bad, "getAndAddLong in a byte[]", U.getAndAddLong(bytes, A8, 1), 0x0102030405060708L);
        check(bad, "compareAndSwapInt in a byte[]", U.compareAndSwapInt(bytes, A8 + 8, 0, 9), true);
        check(bad, "after the atomics", U.getLong(bytes, A8) + " " + U.getInt(bytes, A8 + 8), 0x0102030405060709L + " 9");
        // A facade's unaligned accesses, in either byte order.
        byte[] raw = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11};
        check(bad, "getLongUnaligned", UnsafeApi.getLongUnaligned(raw, BYTES + 1), ByteBuffer.wrap(raw).order(ByteOrder.nativeOrder()).getLong(1));
        check(bad, "getLongUnaligned big-endian", UnsafeApi.getLongUnaligned(raw, BYTES + 3, true), ByteBuffer.wrap(raw).getLong(3));
        check(bad, "getIntUnaligned little-endian", UnsafeApi.getIntUnaligned(raw, BYTES + 2, false),
                ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).getInt(2));
        UnsafeApi.putIntUnaligned(raw, BYTES + 5, 0x0a0b0c0d, true);
        check(bad, "putIntUnaligned big-endian", ByteBuffer.wrap(raw).getInt(5), 0x0a0b0c0d);
        // Whole elements of the array's own type, every flavour on one element.
        Object[] refs = new Object[2];
        U.putObject(refs, REFS + U.arrayIndexScale(Object[].class), "x");
        check(bad, "putObject", refs[1], "x");
        check(bad, "compareAndSwapObject", U.compareAndSwapObject(refs, REFS, null, "y") + " " + refs[0], "true y");
        check(bad, "getAndSetObject", U.getAndSetObject(refs, REFS, "z") + " " + UnsafeApi.getReferenceAcquire(refs, REFS), "y z");
        return bad.length() == 0 ? "ok" : bad.toString().trim();
    }

    private static void check(StringBuilder bad, String what, Object got, Object expected) {
        if (!got.equals(expected)) {
            bad.append(what).append(": ").append(got).append(" not ").append(expected).append("; ");
        }
    }

    /**
     * Atomics that aren't one element of the array's type nor whole elements aligned to their width, on one
     * thread: part of an element (a byte or short CAS in an int, an int CAS in a long, as the JDK's sub-word CAS is a
     * CAS of the aligned word holding it), another type of the element's width (a float CAS on an int[]), and, if
     * {@code unaligned}, across elements not aligned to their width. Prints "ok", or what differed.
     */
    public static String atomics(String unalignedToo) {
        boolean unaligned = Boolean.parseBoolean(unalignedToo);
        StringBuilder bad = new StringBuilder();
        boolean little = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
        long[] longs = new long[2];
        check(bad, "compareAndSwapInt in a long", U.compareAndSwapInt(longs, LONGS + 4, 0, 7), true);
        check(bad, "after it", longs[0], little ? 7L << 32 : 7L);
        check(bad, "failing compareAndSwapInt in a long", U.compareAndSwapInt(longs, LONGS + 4, 0, 8), false);
        int[] ints = new int[2];
        check(bad, "compareAndSetByte in an int", UnsafeApi.compareAndSetByte(ints, INTS + 1, (byte) 0, (byte) 5), true);
        check(bad, "after it", ints[0], little ? 5 << 8 : 5 << 16);
        check(bad, "compareAndExchangeShort in an int", UnsafeApi.compareAndExchangeShort(ints, INTS + 6, (short) 0, (short) -2), (short) 0);
        check(bad, "after it", ints[1], little ? 0xfffe0000 : 0xfffe);
        check(bad, "getAndAddByte in an int", UnsafeApi.getAndAddByte(ints, INTS + 1, (byte) 3), (byte) 5);
        check(bad, "getAndBitwiseOrShort in an int", UnsafeApi.getAndBitwiseOrShort(ints, INTS + 6, (short) 1), (short) -2);
        check(bad, "getAndSetByte in an int", UnsafeApi.getAndSetByte(ints, INTS + 1, (byte) -1), (byte) 8);
        check(bad, "after them", ints[0] + " " + ints[1], (little ? 0xff00 : 0xff0000) + " " + (little ? 0xffff0000 : 0xffff));
        int[] floats = new int[1];
        check(bad, "compareAndSetFloat on an int[]", UnsafeApi.compareAndSetFloat(floats, INTS, 0f, 1.5f), true);
        check(bad, "getAndAddFloat on an int[]", UnsafeApi.getAndAddFloat(floats, INTS, 1f), 1.5f);
        check(bad, "after them", floats[0], Float.floatToRawIntBits(2.5f));
        float[] reals = new float[1];
        check(bad, "compareAndSwapInt on a float[]", U.compareAndSwapInt(reals, U.arrayBaseOffset(float[].class), 0, Float.floatToRawIntBits(3f)), true);
        check(bad, "after it", reals[0], 3f);
        if (unaligned) {
            byte[] bytes = new byte[32];
            check(bad, "unaligned compareAndSwapLong", U.compareAndSwapLong(bytes, A8 + 4, 0, -1L), true);
            check(bad, "after it", U.getLong(bytes, A8) + " " + U.getLong(bytes, A8 + 8), (little ? 0xffffffff00000000L : 0xffffffffL) + " "
                    + (little ? 0xffffffffL : 0xffffffff00000000L));
            int[] two = new int[2];
            check(bad, "getAndAddInt across two ints", U.getAndAddInt(two, INTS + 2, 0x10001), 0);
            check(bad, "after it", U.getInt(two, INTS + 2), 0x10001);
        }
        return bad.length() == 0 ? "ok" : bad.toString().trim();
    }

    /**
     * Two threads each add 1 twice to the same int, by {@code how}: {@code unaligned} across two ints of an int[]
     * ({@code getAndAddInt}), {@code part} a byte of an int ({@code getAndAddByte}), {@code aligned} a long in a
     * byte[]. Prints the sum, always 4: each add is atomic.
     */
    public static String counter(String how) throws InterruptedException {
        int[] ints = new int[2];
        byte[] bytes = new byte[32];
        Runnable add = () -> {
            for (int k = 0; k < 2; k++) {
                switch (how) {
                    case "unaligned" -> U.getAndAddInt(ints, INTS + 2, 1);
                    case "part" -> UnsafeApi.getAndAddByte(ints, INTS + 2, (byte) 1);
                    case "aligned" -> U.getAndAddLong(bytes, A8, 1);
                    default -> throw new IllegalArgumentException(how);
                }
            }
        };
        Thread t = new Thread(add);
        t.start();
        add.run();
        t.join();
        return String.valueOf(switch (how) {
            case "unaligned" -> U.getInt(ints, INTS + 2);
            case "part" -> UnsafeApi.getByte(ints, INTS + 2);
            default -> U.getLong(bytes, A8);
        });
    }

    /**
     * Single-copy atomicity of a wide access over several elements: one thread writes -1 as a long, by
     * {@code Unsafe.putLong}, over zeroes; another reads it as a long. {@code how}: {@code aligned} in a byte[] at
     * an 8-byte aligned offset, {@code ints} over two ints of an int[] at an aligned offset, {@code unaligned} in a
     * byte[] 4 bytes off, {@code odd} 1 byte off. Prints "0", "-1" or "torn".
     */
    public static String wide(String how) throws InterruptedException {
        byte[] bytes = new byte[32];
        int[] ints = new int[4];
        Object array = how.equals("ints") ? ints : bytes;
        long at = switch (how) {
            case "aligned" -> A8;
            case "ints" -> INTS + (INTS % 8);
            case "unaligned" -> A8 + 4;
            case "odd" -> A8 + 1;
            default -> throw new IllegalArgumentException(how);
        };
        Thread w = new Thread(() -> U.putLong(array, at, -1L));
        w.start();
        long seen = U.getLong(array, at);
        w.join();
        return seen == 0 || seen == -1 ? String.valueOf(seen) : "torn";
    }

    /** What the sandbox refuses, by {@code how}: an access it can't model as an element or as bytes. */
    public static String refused(String how) {
        long[] longs = new long[2];
        Object[] refs = new Object[2];
        byte[] bytes = new byte[32];
        Object r = switch (how) {
            case "outside" -> U.getLong(longs, LONGS + 16);
            case "referenceInPrimitive" -> U.getObject(longs, LONGS);
            case "primitiveInReference" -> U.getLong(refs, REFS);
            case "unalignedCas" -> U.compareAndSwapLong(bytes, A8 + 4, 0, 1);
            case "unalignedPartCas" -> UnsafeApi.compareAndSetShort(longs, LONGS + 3, (short) 0, (short) 1);
            default -> throw new IllegalArgumentException(how);
        };
        return String.valueOf(r);
    }
}

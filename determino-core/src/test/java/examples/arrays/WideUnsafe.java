package examples.arrays;

import java.lang.reflect.Field;

/**
 * Two threads put a {@code long} into the same eight bytes of a {@code byte[]} with {@code Unsafe.putLong}, and a third
 * reads them with {@code Unsafe.getLong}, with no synchronisation at all, as racy readers of Netty's heap buffers and
 * Agrona's buffers do. An aligned 8-byte access is single-copy atomic on HotSpot, so the reader sees 0, one write or
 * the other, never bytes of both. Argument: "long" (offset 0) or "int" (an int put and got at offset 4 of an
 * {@code int}-aligned pair of {@code short}s). Prints what the reader saw, in hex, then the low element as a wide read
 * sees it after the main thread stores 9 into it (always 9: a narrow store reaches the wide location).
 */
public class WideUnsafe {
    static final byte[] bytes = new byte[16];
    static final short[] shorts = new short[4];

    @SuppressWarnings("deprecation")
    public static void main(String[] args) throws Exception {
        Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        sun.misc.Unsafe u = (sun.misc.Unsafe) f.get(null);
        boolean ints = args.length > 0 && args[0].equals("int");
        long base = ints ? u.arrayBaseOffset(short[].class) + 4 : u.arrayBaseOffset(byte[].class);
        Object array = ints ? shorts : bytes;
        Thread one = new Thread(() -> {
            if (ints) {
                u.putInt(array, base, 0x01010101);
            } else {
                u.putLong(array, base, 0x0101010101010101L);
            }
        });
        Thread two = new Thread(() -> {
            if (ints) {
                u.putInt(array, base, 0x02020202);
            } else {
                u.putLong(array, base, 0x0202020202020202L);
            }
        });
        long[] seen = new long[1];
        Thread reader = new Thread(() -> seen[0] = ints ? u.getInt(array, base) : u.getLong(array, base));
        one.start();
        two.start();
        reader.start();
        one.join();
        two.join();
        reader.join();
        if (ints) {
            shorts[2] = 9;
        } else {
            bytes[0] = 9;
        }
        long after = ints ? u.getInt(array, base) & 0xffff : u.getLong(array, base) & 0xff;
        System.out.println(Long.toHexString(seen[0]) + " " + after);
    }
}

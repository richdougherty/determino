package examples.arrays;

import java.lang.reflect.Field;

/**
 * Netty's heap buffers: a {@code long} written into a {@code byte[]} with {@code Unsafe.putLong}
 * (or bytes copied in with {@code Unsafe.copyMemory}), published through a plain flag, read back
 * byte by byte. The bytes are ordinary elements to the reader: without happens-before it may see
 * old ones. Argument: "putLong" or "copyMemory"; prints the first and last byte read.
 */
public class UnsafeThenFlag {
    static final byte[] buf = new byte[8];
    static boolean ready;

    @SuppressWarnings("deprecation")
    public static void main(String[] args) throws Exception {
        Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        sun.misc.Unsafe u = (sun.misc.Unsafe) f.get(null);
        long base = u.arrayBaseOffset(byte[].class);
        boolean copy = args.length > 0 && args[0].equals("copyMemory");
        Thread writer = new Thread(() -> {
            if (copy) {
                u.copyMemory(new byte[] {1, 1, 1, 1, 1, 1, 1, 1}, base, buf, base, 8);
            } else {
                u.putLong(buf, base, 0x0101010101010101L);
            }
            ready = true;
        });
        writer.start();
        while (!ready) {
            Thread.onSpinWait();
        }
        System.out.println(buf[0] + " " + buf[7]);
        writer.join();
    }
}

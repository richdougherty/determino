package examples.platform;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * What a library sees when it probes the platform, and whether every route by which bytes and wider values alias
 * agrees with the byte order it is told: each writes {@code 0x01020304} wide and reads the first byte back (1 on a
 * big-endian platform, 4 on a little-endian one).
 */
public final class Probe {
    private Probe() {}

    public static String names() {
        return System.getProperty("os.name") + " " + System.getProperty("os.arch") + " "
                + System.getProperty("sun.cpu.endian") + " " + System.getProperty("sun.arch.data.model") + " "
                + ByteOrder.nativeOrder();
    }

    static sun.misc.Unsafe unsafe() throws ReflectiveOperationException {
        Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        return (sun.misc.Unsafe) f.get(null);
    }

    /** The first byte after a wide write, by each route: native-order VarHandle, Unsafe on byte[], off-heap, ByteBuffer. */
    public static String firstBytes() throws ReflectiveOperationException {
        StringBuilder out = new StringBuilder();
        byte[] b = new byte[8];
        VarHandle ints = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.nativeOrder());
        ints.set(b, 0, 0x01020304);
        out.append(b[0]).append(' ');

        sun.misc.Unsafe u = unsafe();
        byte[] c = new byte[8];
        long base = u.arrayBaseOffset(byte[].class);
        u.putInt(c, base, 0x01020304);
        out.append(c[0]).append(' ').append(Integer.toHexString(u.getInt(c, base))).append(' ');

        long address = u.allocateMemory(8);
        try {
            u.putInt(address, 0x01020304);
            out.append(u.getByte(address)).append(' ').append(Integer.toHexString(u.getInt(address))).append(' ');
            u.putLong(address, 0x0102030405060708L);
            out.append(Integer.toHexString(u.getInt(address))).append(' ');
            u.compareAndSwapInt(null, address, u.getInt(address), 0x0a0b0c0d);
            out.append(u.getByte(address)).append(' ');
        } finally {
            u.freeMemory(address);
        }

        ByteBuffer buf = ByteBuffer.allocate(4).order(ByteOrder.nativeOrder());
        buf.putInt(0, 0x01020304);
        out.append(buf.get(0));
        return out.toString();
    }

    /**
     * Whether the platform allows unaligned access, read as Netty's {@code PlatformDependent0} reads it on JDK 9 and
     * later: {@code java.nio.Bits.UNALIGNED} through {@code sun.misc.Unsafe}'s static base and offset, no access
     * check needed.
     */
    public static String bitsUnaligned() throws ReflectiveOperationException {
        sun.misc.Unsafe u = unsafe();
        Field f = Class.forName("java.nio.Bits", false, ClassLoader.getSystemClassLoader()).getDeclaredField("UNALIGNED");
        @SuppressWarnings("deprecation")
        Object base = u.staticFieldBase(f);
        @SuppressWarnings("deprecation")
        long offset = u.staticFieldOffset(f);
        return String.valueOf(u.getBoolean(base, offset));
    }
}

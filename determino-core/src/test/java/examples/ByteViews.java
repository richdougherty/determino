package examples;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** VarHandles that view bytes as wider values, made in guest code or (as here, statically) by the JDK. */
public class ByteViews {
    static final VarHandle LONGS = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);
    static final VarHandle INTS = MethodHandles.byteBufferViewVarHandle(int[].class, ByteOrder.BIG_ENDIAN);

    public static String readAndWrite() {
        byte[] b = new byte[16];
        LONGS.set(b, 8, 0x0102030405060708L);
        long l = (long) LONGS.get(b, 8);
        ByteBuffer buf = ByteBuffer.allocate(8);
        INTS.set(buf, 4, 42);
        return Long.toHexString(l) + " " + b[8] + " " + (int) INTS.get(buf, 4);
    }
}

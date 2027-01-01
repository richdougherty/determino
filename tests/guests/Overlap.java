import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;

/** Stores of a byte and of the four bytes around it, one right after the other. */
public class Overlap {
    static final VarHandle INT = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);
    static final byte[] bytes = new byte[8];

    public static void main(String[] args) {
        // The first time links each access.
        for (int i = 0; i < 2; i++) {
            INT.set(bytes, 0, 0x11223344);
            VarHandle.fullFence();
            stores();
        }
        System.out.println(Integer.toHexString((int) INT.get(bytes, 0)));
    }

    static void stores() {
        bytes[1] = 0x55;
        INT.set(bytes, 0, 0x11225544); // the same value
        VarHandle.fullFence();
        bytes[1] = 0x66;
        INT.set(bytes, 0, 0x66); // another one
    }
}

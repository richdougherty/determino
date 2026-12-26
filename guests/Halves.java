import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;

/** Two threads store to the halves of eight bytes, and one loads them all: in two loads and in one. */
public class Halves {
    static final VarHandle INT = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.nativeOrder());
    static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.nativeOrder());
    static final byte[] both = new byte[8];
    static int other;
    static long all;

    public static void main(String[] args) throws InterruptedException {
        // Each access is linked here, before the threads come to it.
        put(0, 0);
        half(0);
        whole();
        Thread s = new Thread(() -> {
            put(0, 1);
            other = half(4);
            all = whole();
        });
        Thread t = new Thread(() -> put(4, 2));
        s.start();
        t.start();
        s.join();
        t.join();
        System.out.println(other + "," + Long.toHexString(all));
    }

    static void put(int at, int value) {
        INT.set(both, at, value);
    }

    static int half(int at) {
        return (int) INT.get(both, at);
    }

    static long whole() {
        return (long) LONG.get(both, 0);
    }
}

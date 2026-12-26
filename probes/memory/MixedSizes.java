// flags: ; seconds: 300; arguments: 4000000
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Volatile accesses of two sizes to the same bytes, through the view handles of a direct buffer. One thread writes a long, one an int over
 * its first half, and a third reads the long twice. Counted: the first read sees the int alone, and the second the int with the long's other
 * half. In one order of all volatile accesses the first says that the int came first, and the second that the long did.
 */
public class MixedSizes {
    static final VarHandle L = MethodHandles.byteBufferViewVarHandle(long[].class, ByteOrder.nativeOrder());
    static final VarHandle I = MethodHandles.byteBufferViewVarHandle(int[].class, ByteOrder.nativeOrder());
    static final long WIDE = 0x1111111122222222L; static final int NARROW = 0x33333333;
    static void storeLong(ByteBuffer a, int at, long v) { L.setVolatile(a, at, v); }
    static void storeInt(ByteBuffer a, int at, int v) { I.setVolatile(a, at, v); }
    static long loadLong(ByteBuffer a, int at) { return (long) L.getVolatile(a, at); }
    static volatile int round = -1, done8 = -1, done4 = -1;
    static int sink8, sink4, sinkR;
    public static void main(String[] args) throws Exception {
        int n = Integer.parseInt(args[0]);
        ByteBuffer t = ByteBuffer.allocateDirect(8); storeInt(t, 0, NARROW); long alone = loadLong(t, 0);
        storeLong(t, 0, WIDE); storeInt(t, 0, NARROW); long both = loadLong(t, 0);
        ByteBuffer b = ByteBuffer.allocateDirect(16 * n); // round i uses bytes 16i to 16i+7
        long[] r1 = new long[n], r2 = new long[n];
        int[] d8 = new int[n], d4 = new int[n], dr = new int[n];
        java.util.SplittableRandom rnd = new java.util.SplittableRandom(1);
        for (int i = 0; i < n; i++) { d8[i] = rnd.nextInt(200); d4[i] = rnd.nextInt(200); dr[i] = rnd.nextInt(200); }
        Thread w8 = new Thread(() -> { int x = 0; for (int i = 0; i < n; i++) { while (round != i) Thread.onSpinWait();
            for (int k = 0; k < d8[i]; k++) x += k; storeLong(b, 16 * i, WIDE); done8 = i; } sink8 = x; });
        Thread w4 = new Thread(() -> { int x = 0; for (int i = 0; i < n; i++) { while (round != i) Thread.onSpinWait();
            for (int k = 0; k < d4[i]; k++) x += k; storeInt(b, 16 * i, NARROW); done4 = i; } sink4 = x; });
        w8.start(); w4.start();
        for (int i = 0; i < n; i++) { int a = 16 * i; round = i; for (int k = 0; k < dr[i]; k++) sinkR += k;
            r1[i] = loadLong(b, a); r2[i] = loadLong(b, a); while (done8 != i || done4 != i) Thread.onSpinWait(); }
        w8.join(); w4.join(); int hit = 0, late = 0, first = 0;
        for (int i = 0; i < n; i++) { if (r1[i] == alone) { first++; if (r2[i] == both) { hit++; if (i > n / 2) late++; } } }
        System.out.println(System.getProperty("java.version") + " " + System.getProperty("os.arch") + ": rounds " + n
            + ", first read saw the int alone: " + first + ", and then the second saw it over the long: " + hit + " (in the second half: " + late + ")");
    }
}

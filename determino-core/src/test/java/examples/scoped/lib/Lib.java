package examples.scoped.lib;

import examples.scoped.State;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicInteger;

/** One side's code in the {@link examples.scoped.Programs}: the same methods as {@link examples.scoped.app.App}, in another package. */
public final class Lib {
    private Lib() {}

    public static void lbLeft(State s) {
        s.r1 = s.x;
        s.y = 1;
    }

    public static void lbRight(State s) {
        s.r2 = s.y;
        s.x = 1;
    }

    public static void write(State s) {
        s.x = 1;
        s.y = 1;
    }

    public static void read(State s) {
        s.r1 = s.y;
        s.r2 = s.x;
    }

    public static void spin(State s) {
        while (s.x == 0) {
            // Spin.
        }
        s.r1 = 1;
    }

    public static int x(State s) {
        return s.x;
    }

    public static void stop(State s) {
        s.x = 1;
    }

    public static boolean weakCas(AtomicInteger a) {
        return a.weakCompareAndSetPlain(0, 1);
    }

    public static void writeUnsharedLock(State s) {
        s.x = 1;
        synchronized (new Object()) {
            // Nothing.
        }
        s.y = 1;
    }

    public static void readUnsharedLock(State s) {
        s.r1 = s.y;
        synchronized (new Object()) {
            // Nothing.
        }
        s.r2 = s.x;
    }

    public static void writeTwoBlocks(State s) {
        synchronized (s) {
            s.x = 1;
        }
        synchronized (s) {
            s.y = 1;
        }
    }

    /** A volatile store between the plain ones: a barrier, in this class's code. */
    public static void writeWithBarrier(State s) {
        s.x = 1;
        s.v = 1;
        s.y = 1;
    }

    public static void fence(State s) {
        s.v = 1;
    }

    /** The barrier between this class's plain stores is in the other class's code. */
    public static void writeAroundOthersBarrier(State s) {
        s.x = 1;
        examples.scoped.app.App.fence(s);
        s.y = 1;
    }

    public static State.Node head(State s) {
        return s.head;
    }

    public static int value(State.Node n) {
        return n.value;
    }

    public static int sx() {
        return State.sx;
    }

    /** An int view of a byte array, in the machine's order. */
    private static final VarHandle INTS = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.nativeOrder());

    public static boolean weakCasByteView(byte[] b) {
        return INTS.weakCompareAndSetPlain(b, 0, 0, 1);
    }

    /** An int view of a byte buffer, in the machine's order. */
    private static final VarHandle BUFFER_INTS =
            MethodHandles.byteBufferViewVarHandle(int[].class, ByteOrder.nativeOrder());

    public static boolean weakCasBufferView(ByteBuffer b) {
        return BUFFER_INTS.weakCompareAndSetPlain(b, 0, 0, 1);
    }

    /** Message passing through atomics' plain stores. */
    public static void writeSetPlain(AtomicInteger x, AtomicInteger y) {
        x.setPlain(1);
        y.setPlain(1);
    }

    public static void readGetPlain(State s, AtomicInteger x, AtomicInteger y) {
        s.r1 = y.getPlain();
        s.r2 = x.getPlain();
    }

    /** Message passing through a byte view's plain stores: x at 0, y at 4. */
    public static void writeByteView(byte[] b) {
        INTS.set(b, 0, 1);
        INTS.set(b, 4, 1);
    }

    public static void readByteView(State s, byte[] b) {
        s.r1 = (int) INTS.get(b, 4);
        s.r2 = (int) INTS.get(b, 0);
    }
}

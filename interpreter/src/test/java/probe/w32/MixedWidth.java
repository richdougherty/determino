package probe.w32;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/**
 * A long stored whole (a release store through a VarHandle) and read back by the same thread with a plain read,
 * which on some platforms is two reads of a word each: the thread must see its own store. JCTools' queues read
 * their own index this way.
 */
public class MixedWidth {
    static final VarHandle X;
    static {
        try {
            X = MethodHandles.lookup().findVarHandle(MixedWidth.class, "x", long.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    long x;

    public static Object run() throws Exception {
        MixedWidth m = new MixedWidth();
        long[] seen = new long[2];
        Thread other = new Thread(() -> seen[1] = m.x);
        other.start();
        X.setRelease(m, 0x100000002L);
        seen[0] = m.x;
        other.join();
        return Long.toHexString(seen[0]) + "," + Long.toHexString(seen[1]);
    }
}

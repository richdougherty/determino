package probe.left;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/**
 * As InitEnd, for a class without an initializer: its first use initializes it at once, and that waits for the
 * thread's stores as the end of an initializer does. On AArch64 the second of the two stores before it may be there first.
 */
public class InitAtOnce {
    static int a;
    static int b;
    static final VarHandle B;

    static {
        try {
            B = MethodHandles.lookup().findStaticVarHandle(InitAtOnce.class, "b", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static final class Plain {
    }

    public static Object run() throws Exception {
        int[] seen = new int[2];
        Object[] made = new Object[1];
        Thread reads = new Thread(() -> {
            seen[0] = (int) B.getAcquire();
            seen[1] = a;
        });
        Thread uses = new Thread(() -> {
            a = 1;
            b = 1;
            made[0] = new Plain();
        });
        reads.start();
        uses.start();
        reads.join();
        uses.join();
        return seen[0] + "," + seen[1];
    }
}

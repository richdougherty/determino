package probe.left;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** The last two stores of a class's initializer, seen by a thread that does not use the class: on AArch64 the second may be there first. */
public class InitEnd {
    static int a;
    static int b;
    static final VarHandle B;

    static {
        try {
            B = MethodHandles.lookup().findStaticVarHandle(InitEnd.class, "b", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static final class Lazy {
        static int used;

        static {
            a = 1;
            b = 1;
        }
    }

    public static Object run() throws Exception {
        int[] seen = new int[2];
        Thread reads = new Thread(() -> {
            seen[0] = (int) B.getAcquire();
            seen[1] = a;
        });
        Thread uses = new Thread(() -> Lazy.used++);
        reads.start();
        uses.start();
        reads.join();
        uses.join();
        return seen[0] + "," + seen[1];
    }
}

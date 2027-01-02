import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** Two threads that each store to one field and then swap the other. */
public class Crossed {
    static final VarHandle A, B;
    static long a, b;

    static {
        try {
            A = MethodHandles.lookup().findStaticVarHandle(Crossed.class, "a", long.class);
            B = MethodHandles.lookup().findStaticVarHandle(Crossed.class, "b", long.class);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    static boolean swaps(VarHandle field, long from) {
        return field.weakCompareAndSetPlain(from, 2L);
    }

    public static void main(String[] args) throws Exception {
        // The one place that swaps is linked before the threads come to it.
        swaps(A, 1);
        swaps(B, 1);
        Thread one = new Thread(() -> {
            b = 1;
            swaps(A, 0);
        });
        Thread other = new Thread(() -> {
            a = 1;
            swaps(B, 0);
        });
        one.start();
        other.start();
        one.join();
        other.join();
        System.out.println(a > 0 && b > 0);
    }
}

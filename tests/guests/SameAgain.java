import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** A weak compare-and-set that puts the same number there again: whether it did can't be seen from the field. */
public class SameAgain {
    static final VarHandle X;
    static int x = 7;

    static {
        try {
            X = MethodHandles.lookup().findStaticVarHandle(SameAgain.class, "x", int.class);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    public static void main(String[] args) {
        System.out.println(X.weakCompareAndSetPlain(7, 7));
    }
}

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** What a {@code VarHandle} for the elements of one kind of array does with an array of another kind, or with something else. */
public class WrongArrays {
    static final VarHandle INTS = MethodHandles.arrayElementVarHandle(int[].class);
    static final VarHandle BYTES = MethodHandles.arrayElementVarHandle(byte[].class);
    static final VarHandle BOOLEANS = MethodHandles.arrayElementVarHandle(boolean[].class);

    static int plain(Object a, int i) {
        return (int) INTS.get(a, i);
    }

    static int ordered(Object a, int i) {
        return (int) INTS.getVolatile(a, i);
    }

    static void store(Object a, int i) {
        INTS.setRelease(a, i, 7);
    }

    static boolean swap(Object a, int i) {
        return INTS.compareAndSet(a, i, 7, 9);
    }

    static byte ofBytes(Object a, int i) {
        return (byte) BYTES.get(a, i);
    }

    static boolean ofBooleans(Object a, int i) {
        return (boolean) BOOLEANS.getAcquire(a, i);
    }

    static void say(String what, java.util.concurrent.Callable<Object> c) {
        Object end;
        try {
            end = c.call();
        } catch (Throwable e) {
            end = e;
        }
        System.out.println(what + ": " + end);
    }

    static void all(Object ints, Object bytes, Object booleans, int i) {
        say("get", () -> plain(ints, i));
        say("getVolatile", () -> ordered(ints, i));
        say("setRelease", () -> {
            store(ints, i);
            return "done";
        });
        say("compareAndSet", () -> swap(ints, i));
        say("a byte", () -> ofBytes(bytes, i));
        say("a boolean", () -> ofBooleans(booleans, i));
    }

    public static void main(String[] args) {
        all(new int[2], new byte[2], new boolean[2], 1);
        System.out.println("now others");
        all(new byte[2], new boolean[2], new byte[2], 1);
        all(new float[2], new int[2], "text", 1);
        all(null, null, null, 1);
        all(new int[2], new byte[2], new boolean[2], 2);
    }
}

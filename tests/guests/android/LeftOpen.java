import java.lang.reflect.Method;
import java.util.function.DoubleBinaryOperator;

/** Which bits a result has that is no number, and what the system's library says of itself. */
public class LeftOpen {
    interface Floats {
        float of(float a, float b);
    }

    static Object c(String of, String name) throws Throwable {
        Method m = Class.forName(of).getDeclaredMethod(name);
        m.setAccessible(true);
        return m.invoke(null);
    }

    static void floats(String name, int[] all, Floats f) {
        for (int a : all) {
            StringBuilder s = new StringBuilder(name + " " + Integer.toHexString(a) + ":");
            for (int b : all) {
                float made = f.of(Float.intBitsToFloat(a), Float.intBitsToFloat(b));
                s.append(" ").append(Integer.toHexString(Float.floatToRawIntBits(made)));
            }
            System.out.println(s);
        }
    }

    static void doubles(String name, long[] all, DoubleBinaryOperator f) {
        for (long a : all) {
            StringBuilder s = new StringBuilder(name + " " + Long.toHexString(a) + ":");
            for (long b : all) {
                double made = f.applyAsDouble(Double.longBitsToDouble(a), Double.longBitsToDouble(b));
                s.append(" ").append(Long.toHexString(Double.doubleToRawLongBits(made)));
            }
            System.out.println(s);
        }
    }

    public static void main(String[] args) throws Throwable {
        for (String s : (String[]) c("java.lang.System", "specialProperties")) {
            if (!s.startsWith("java.library.path")) System.out.println(s);
        }
        System.out.println(c("com.android.icu.util.Icu4cMetadata", "getTzdbVersion"));
        Method m = Class.forName("android.system.Os").getDeclaredMethod("strsignal", int.class);
        for (int i : new int[] {-1, 0, 11, 30, 31, 32, 41, 42, 64, 65}) System.out.println(m.invoke(null, i));

        int[] f = {0x7fc00001, 0xffc00002, 0x7f800003, 0xff800009, 0x3f800000, 0x7f800000, 0xff800000, 0};
        floats("+", f, (a, b) -> a + b);
        floats("-", f, (a, b) -> a - b);
        floats("*", f, (a, b) -> a * b);
        floats("/", f, (a, b) -> a / b);
        floats("%", f, (a, b) -> a % b);
        long[] d = {0x7ff8L << 48, 0xfff8000000000001L, 0x7ff0000000000001L, 0xfff0000000000009L, 0x3ff0L << 48,
                0x7ff0L << 48, 0xfff0L << 48, 0};
        doubles("+", d, (a, b) -> a + b);
        doubles("-", d, (a, b) -> a - b);
        doubles("*", d, (a, b) -> a * b);
        doubles("/", d, (a, b) -> a / b);
        doubles("%", d, (a, b) -> a % b);
    }
}

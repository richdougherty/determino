import java.lang.reflect.*;
import java.util.*;

/**
 * What the functions of Math and StrictMath give for infinities, zeros, what is no number, and the like: as floats, as the
 * last bits of a double are open, and so are the bits of what is no number.
 */
public class SpecialNumbers {
    static final double[] OF = {
        0.0, -0.0, 1, -1, 2, -2, 0.5, -0.5, 3, -3, 1e300, Double.MIN_VALUE, Double.MIN_NORMAL, Double.MAX_VALUE,
        Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN, 9007199254740992.0, -9007199254740991.0, 1 + 1e-15, 
        709.8, 2147483647.5, -2.5,
    };

    static String shown(Object o) {
        return o instanceof Double d ? (d == Math.rint(d) && (Math.abs(d) < 1e15 || Double.isInfinite(d)) ? d.toString() : "f" + Integer.toHexString(Float.floatToIntBits((float) (double) d))) : o instanceof Float f ? Integer.toHexString(Float.floatToIntBits(f)) : String.valueOf(o);
    }

    static Object as(Class<?> c, double d) {
        return c == double.class ? (Object) d : c == float.class ? (Object) (float) d : c == int.class ? (Object) (int) d : c == long.class ? (Object) (long) d : null;
    }

    public static void main(String[] args) throws Exception {
        for (Class<?> c : new Class<?>[] {Math.class, StrictMath.class}) {
            Method[] all = c.getMethods();
            Arrays.sort(all, Comparator.comparing(Method::toString));
            for (Method m : all) {
                if (!Modifier.isStatic(m.getModifiers()) || m.getName().equals("random")) continue;
                Class<?>[] of = m.getParameterTypes();
                boolean real = false;
                for (Class<?> p : of) real |= p == double.class;
                if (!real || of.length > 2) continue;
                StringBuilder s = new StringBuilder(c.getSimpleName() + "." + m.getName() + Arrays.toString(of) + ":");
                long sum = 0;
                for (double a : OF) {
                    if (of.length == 1) {
                        s.append(' ').append(shown(m.invoke(null, as(of[0], a))));
                        continue;
                    }
                    StringBuilder row = new StringBuilder();
                    for (double b : OF) row.append(' ').append(shown(m.invoke(null, as(of[0], a), as(of[1], b))));
                    s.append("\n  ").append(a).append(':').append(row);
                }
                System.out.println(s);
            }
        }
    }
}

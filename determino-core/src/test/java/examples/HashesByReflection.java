package examples;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;

/** Hashes asked for through {@code Method.invoke} and method handles. */
public class HashesByReflection {
    private record Point(int x) {}

    /** The hash of an object by its identity, of an enum's constant and of a record. */
    public static String hashes() throws Throwable {
        Method hash = Object.class.getMethod("hashCode"), enums = Enum.class.getMethod("hashCode");
        MethodHandle handle =
                MethodHandles.lookup().findVirtual(Object.class, "hashCode", MethodType.methodType(int.class));
        Object o = new Object();
        Object seconds = TimeUnit.SECONDS;
        Point p = new Point(3);
        String direct = o.hashCode() + " " + seconds.hashCode() + " " + p.hashCode();
        String reflected = hash.invoke(o) + " " + enums.invoke(seconds) + " " + hash.invoke(p);
        String handled = (int) handle.invokeExact(o) + " " + (int) handle.invokeExact(seconds) + " "
                + (int) handle.invoke(p);
        return direct.equals(reflected) && direct.equals(handled)
                ? "the same: " + direct
                : direct + ", by reflection " + reflected + ", by a handle " + handled;
    }
}

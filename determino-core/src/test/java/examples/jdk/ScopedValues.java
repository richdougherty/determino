package examples.jdk;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Scoped values as keys, and their text. By reflection: they are a preview before JDK 25. */
public final class ScopedValues {
    private ScopedValues() {}

    public static String hashes() throws ReflectiveOperationException {
        Method make = Class.forName("java.lang.ScopedValue").getMethod("newInstance");
        Object a = make.invoke(null), b = make.invoke(null);
        Map<Object, String> of = new HashMap<>();
        of.put(a, "a");
        of.put(b, "b");
        return a.hashCode() + " " + Objects.hash(a, b) + " " + new HashSet<>(List.of(a, b)).hashCode() + " " + a + " " + of.values()
                + (a.toString().endsWith("@" + Integer.toHexString(a.hashCode())) ? " as its text says" : " unlike its text");
    }
}

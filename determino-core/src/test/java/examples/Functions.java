package examples;

import java.util.function.LongSupplier;

public class Functions {
    public static int counter;

    public static String greet(String name, Integer times) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < times; i++) {
            sb.append("hi ").append(name).append('\n');
        }
        return sb.toString();
    }

    public static long clockViaMethodRef() {
        LongSupplier clock = System::currentTimeMillis;
        return clock.getAsLong();
    }

    /**
     * A method reference whose declaring class has a surrogate (Hashtable) and whose receiver's class
     * is not (Properties), as in pgjdbc's {@code Driver.parseURL}.
     */
    public static String inheritedMethodRef() {
        java.util.Properties p = new java.util.Properties();
        java.util.Map.of("a", "1").forEach(p::putIfAbsent);
        java.util.function.BiFunction<java.util.Properties, Object, Object> get = java.util.Properties::get;
        return p.getProperty("a") + get.apply(p, "a");
    }

    public static int bump() {
        return ++counter;
    }

    public static void boom() {
        throw new IllegalStateException("boom");
    }
}

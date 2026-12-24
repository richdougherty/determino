package examples;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** Walks a class's methods and constructors, as bean introspection does: a JVM's order is unspecified. */
public class ReflectionOrder {
    public static class Bean {
        public Bean() {}

        public Bean(int x) {}

        public Bean(String s) {}

        public void setZ(int z) {}

        public int getA() {
            return 0;
        }

        public void setM(String m) {}

        public void setM(int m) {}

        public String getB() {
            return "";
        }
    }

    public static String report() {
        List<String> names = new ArrayList<>();
        for (Method m : Bean.class.getDeclaredMethods()) {
            names.add(m.getName() + m.getParameterCount() + (m.getParameterCount() > 0 ? m.getParameterTypes()[0].getSimpleName() : ""));
        }
        for (Constructor<?> c : Bean.class.getDeclaredConstructors()) {
            names.add("new" + (c.getParameterCount() > 0 ? c.getParameterTypes()[0].getSimpleName() : ""));
        }
        int publicMethods = Bean.class.getMethods().length;
        String declaresHashCode;
        try {
            Bean.class.getDeclaredMethod("hashCode");
            declaresHashCode = "yes";
        } catch (NoSuchMethodException e) {
            declaresHashCode = "no";
        }
        String hashCodeFrom;
        try {
            hashCodeFrom = Bean.class.getMethod("hashCode").getDeclaringClass().getSimpleName();
        } catch (NoSuchMethodException e) {
            hashCodeFrom = "none";
        }
        return String.join(",", names) + " public=" + (publicMethods > 6) + " declares hashCode: " + declaresHashCode
                + ", hashCode from " + hashCodeFrom;
    }
}

package nz.rd.determino.internal.jdk;

import java.lang.reflect.Field;

/**
 * Reflection in a fixed order: a class's methods and constructors the same in every process (HotSpot's order
 * differs from one to the next, and code that walks them would too), without what the sandbox added to the class.
 * The rewriter sends the program's {@code Class.getMethods} and the like here.
 */
public final class Reflection {
    private Reflection() {}

    /** By name, then parameter types, then return type, then declaring class: the same in every process. */
    private static final java.util.Comparator<java.lang.reflect.Executable> MEMBER_ORDER =
            java.util.Comparator.comparing((java.lang.reflect.Executable m) -> m.getName())
                    .thenComparing(m -> java.util.Arrays.toString(m.getParameterTypes()))
                    .thenComparing(m -> m instanceof java.lang.reflect.Method mm
                            ? mm.getReturnType().getName()
                            : "")
                    .thenComparing(m -> m.getDeclaringClass().getName());

    /**
     * What the sandbox added to a guest class, not what its source declared: static helpers named
     * {@code $determino$N}, and a synthetic {@code hashCode()} giving deterministic identity hashes
     * (javac never makes a synthetic one). Reflection doesn't show them.
     */
    private static boolean injected(java.lang.reflect.Method m) {
        return m.getName().startsWith("$determino$")
                || (m.isSynthetic() && m.getName().equals("hashCode") && m.getParameterCount() == 0);
    }

    private static java.lang.reflect.Method[] visible(java.lang.reflect.Method[] ms) {
        java.lang.reflect.Method[] out =
                java.util.Arrays.stream(ms).filter(m -> !injected(m)).toArray(java.lang.reflect.Method[]::new);
        java.util.Arrays.sort(out, MEMBER_ORDER);
        return out;
    }

    public static java.lang.reflect.Method[] classGetMethods(Class<?> c) {
        java.lang.reflect.Method[] ms = visible(c.getMethods());
        if (java.util.Arrays.stream(ms).noneMatch(m -> m.getName().equals("hashCode") && m.getParameterCount() == 0)
                && !c.isInterface()
                && !c.isPrimitive()
                && !c.isArray()) {
            // A class whose only hashCode() was the injected one still has Object's, publicly.
            try {
                java.lang.reflect.Method[] withObject = java.util.Arrays.copyOf(ms, ms.length + 1);
                withObject[ms.length] = Object.class.getMethod("hashCode");
                java.util.Arrays.sort(withObject, MEMBER_ORDER);
                return withObject;
            } catch (NoSuchMethodException e) {
                throw new IllegalStateException(e);
            }
        }
        return ms;
    }

    public static java.lang.reflect.Method[] classGetDeclaredMethods(Class<?> c) {
        return visible(c.getDeclaredMethods());
    }

    public static java.lang.reflect.Method classGetDeclaredMethod(Class<?> c, String name, Class<?>... types)
            throws NoSuchMethodException {
        java.lang.reflect.Method m;
        try {
            m = c.getDeclaredMethod(name, types);
        } catch (NoSuchMethodException e) {
            m = outside(c, types, e).getDeclaredMethod(name, nz.rd.determino.internal.sandbox.SeamsRt.hostTypes(types));
        }
        if (injected(m)) {
            throw new NoSuchMethodException(c.getName() + "." + name + "()");
        }
        return m;
    }

    public static java.lang.reflect.Method classGetMethod(Class<?> c, String name, Class<?>... types)
            throws NoSuchMethodException {
        java.lang.reflect.Method m;
        try {
            m = c.getMethod(name, types);
        } catch (NoSuchMethodException e) {
            m = outside(c, types, e).getMethod(name, nz.rd.determino.internal.sandbox.SeamsRt.hostTypes(types));
        }
        if (injected(m)) {
            if (m.getName().equals("hashCode") && !c.isInterface()) {
                return Object.class.getMethod("hashCode");
            }
            throw new NoSuchMethodException(c.getName() + "." + name + "()");
        }
        return m;
    }

    /**
     * {@code c}, a class outside the run whose method the program named by the run's copies of the JDK's types (with
     * java.util inside, {@code String.class.getMethod("join", CharSequence.class, Iterable.class)}): looked for again
     * by the host's types, which it declares. Else {@code notFound}, as the program's lookup threw it.
     */
    private static Class<?> outside(Class<?> c, Class<?>[] types, NoSuchMethodException notFound)
            throws NoSuchMethodException {
        if (types == null
                || c.getClassLoader() instanceof nz.rd.determino.internal.sandbox.Program.Loader
                || java.util.Arrays.equals(types, nz.rd.determino.internal.sandbox.SeamsRt.hostTypes(types))) {
            throw notFound;
        }
        return c;
    }

    public static java.lang.reflect.Constructor<?>[] classGetConstructors(Class<?> c) {
        java.lang.reflect.Constructor<?>[] cs = c.getConstructors();
        java.util.Arrays.sort(cs, MEMBER_ORDER);
        return cs;
    }

    public static java.lang.reflect.Constructor<?>[] classGetDeclaredConstructors(Class<?> c) {
        java.lang.reflect.Constructor<?>[] cs = c.getDeclaredConstructors();
        java.util.Arrays.sort(cs, MEMBER_ORDER);
        return cs;
    }

    /**
     * A class's fields, or, where one is of a class that isn't there, the error a JVM gives for them all: the rewritten
     * class has it as an {@code Object}, with the type it had as its signature.
     */
    public static Field[] classGetDeclaredFields(Class<?> c) {
        return present(c.getDeclaredFields());
    }

    /** {@link #classGetDeclaredFields}, of the public fields. */
    public static Field[] classGetFields(Class<?> c) {
        return present(c.getFields());
    }

    /** {@link #classGetDeclaredFields}, of one: a JVM makes them all to find it. */
    public static Field classGetDeclaredField(Class<?> c, String name) throws NoSuchFieldException {
        present(c.getDeclaredFields());
        return c.getDeclaredField(name);
    }

    /** {@link #classGetDeclaredFields}, of one public field. */
    public static Field classGetField(Class<?> c, String name) throws NoSuchFieldException {
        Field f = c.getField(name);
        present(f.getDeclaringClass().getFields());
        return f;
    }

    private static Field[] present(Field[] fields) {
        for (Field f : fields) {
            if (f.getType() == Object.class) {
                try {
                    f.getGenericType();
                } catch (TypeNotPresentException e) {
                    NoClassDefFoundError absent = new NoClassDefFoundError(e.typeName().replace('.', '/'));
                    absent.initCause(e.getCause());
                    throw absent;
                }
            }
        }
        return fields;
    }
}

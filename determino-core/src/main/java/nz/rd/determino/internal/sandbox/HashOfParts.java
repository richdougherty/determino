package nz.rd.determino.internal.sandbox;

import java.lang.annotation.Annotation;
import java.lang.invoke.MethodType;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Proxy;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.Arrays;
import nz.rd.determino.internal.jdk.JdkClasses;

/**
 * The hash of a JDK value that is made up from its parts', where a part may be a class or an enum constant: reflection's
 * types, annotations and method types. The JDK's own code would ask each part for its identity hash from the JVM, another
 * in every run, and what a map of them does would follow (Spring keeps one of types). Here each part is hashed as
 * {@link SeedsRt#hashCode} does.
 *
 * <p>The sums are the ones a program can count on: an annotation's is specified, and libraries with types of their own that
 * equal the JDK's (Gson, Guava) hash them alike.
 */
final class HashOfParts {
    private HashOfParts() {}

    /** Whether values of {@code c} hash so. */
    static boolean covers(Class<?> c) {
        if (c == MethodType.class) {
            return true;
        }
        if (Annotation.class.isAssignableFrom(c)) {
            return Proxy.isProxyClass(c); // The JDK's own: what reads as an annotation's proxy, but isn't, is asked itself.
        }
        return JdkClasses.isJdk(c)
                && (ParameterizedType.class.isAssignableFrom(c)
                        || TypeVariable.class.isAssignableFrom(c)
                        || WildcardType.class.isAssignableFrom(c)
                        || GenericArrayType.class.isAssignableFrom(c)
                        || AnnotatedType.class.isAssignableFrom(c));
    }

    static int hash(Object o) {
        if (o instanceof MethodType t) {
            int h = 31 + of(t.returnType());
            for (int i = 0; i < t.parameterCount(); i++) {
                h = 31 * h + of(t.parameterType(i));
            }
            return h;
        }
        if (o instanceof Annotation a) {
            return JdkClasses.isJdk(Proxy.getInvocationHandler(a).getClass()) ? annotation(a) : a.hashCode();
        }
        if (o instanceof ParameterizedType t) {
            return of(t.getActualTypeArguments()) ^ of(t.getOwnerType()) ^ of(t.getRawType());
        }
        if (o instanceof TypeVariable<?> t) {
            return of(t.getGenericDeclaration()) ^ t.getName().hashCode();
        }
        if (o instanceof WildcardType t) {
            return of(t.getLowerBounds()) ^ of(t.getUpperBounds());
        }
        if (o instanceof GenericArrayType t) {
            return of(t.getGenericComponentType());
        }
        AnnotatedType t = (AnnotatedType) o;
        return 31 * of(t.getType()) + of(t.getAnnotations());
    }

    /** As {@link Annotation#hashCode} says. */
    private static int annotation(Annotation a) {
        int h = 0;
        for (Method member : MEMBERS.get(a.annotationType())) {
            Object value;
            try {
                value = member.invoke(a);
            } catch (IllegalAccessException | InvocationTargetException e) {
                return a.hashCode(); // A member whose value can't be had: the JDK's says how that fails.
            }
            h += 127 * member.getName().hashCode() ^ (value instanceof Object[] all ? of(all) : primitives(value));
        }
        return h;
    }

    private static final ClassValue<Method[]> MEMBERS = new ClassValue<>() {
        @Override
        protected Method[] computeValue(Class<?> type) {
            Method[] members = Arrays.stream(type.getDeclaredMethods())
                    .filter(m -> m.getParameterCount() == 0 && !java.lang.reflect.Modifier.isStatic(m.getModifiers()))
                    .toArray(Method[]::new);
            for (Method m : members) {
                m.trySetAccessible(); // Not for an annotation the JDK keeps to itself, which holds no class or constant.
            }
            return members;
        }
    };

    private static int primitives(Object value) {
        return switch (value) {
            case int[] v -> Arrays.hashCode(v);
            case long[] v -> Arrays.hashCode(v);
            case byte[] v -> Arrays.hashCode(v);
            case short[] v -> Arrays.hashCode(v);
            case char[] v -> Arrays.hashCode(v);
            case boolean[] v -> Arrays.hashCode(v);
            case float[] v -> Arrays.hashCode(v);
            case double[] v -> Arrays.hashCode(v);
            default -> of(value);
        };
    }

    private static int of(Object o) {
        return SeedsRt.objectsHashCode(o);
    }

    private static int of(Object[] all) {
        int h = 1;
        for (Object o : all) {
            h = 31 * h + of(o);
        }
        return h;
    }
}

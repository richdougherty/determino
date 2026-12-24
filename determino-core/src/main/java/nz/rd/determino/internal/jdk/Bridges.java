package nz.rd.determino.internal.jdk;

import java.lang.invoke.CallSite;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.function.BiFunction;

/**
 * Links surrogate JDK code to JDK members it can no longer reach directly. A surrogate copy lives
 * outside its original package and module, so package-private members and non-exported packages
 * are off limits; the rewriter replaces each such access with an {@code invokedynamic} (same stack
 * effect) bootstrapped here with a fully privileged lookup.
 */
public final class Bridges {
    private Bridges() {}

    private static final MethodHandles.Lookup TRUSTED = trustedLookup();

    private static MethodHandles.Lookup trustedLookup() {
        // Null: making a surrogate then fails loudly at the first bridged access.
        return nz.rd.determino.internal.host.HostUnsafe.TRUSTED;
    }

    /**
     * Bootstrap method.
     *
     * @param kind one of static, virtual, getfield, putfield, getstatic, putstatic
     * @param owner the class named in the original instruction, by internal name
     */
    public static CallSite link(MethodHandles.Lookup caller, String name, MethodType type, String kind, String owner)
            throws ReflectiveOperationException {
        if (TRUSTED == null) {
            throw new IllegalStateException("determino: no privileged lookup available for surrogate JDK classes");
        }
        Class<?> c = Class.forName(
                owner.replace('/', '.'), false, caller.lookupClass().getClassLoader());
        MethodHandle mh =
                switch (kind) {
                    case "static" -> findStatic(c, name, type);
                    case "virtual" -> TRUSTED.findVirtual(c, name, type.dropParameterTypes(0, 1));
                    case "getfield" -> TRUSTED.findGetter(c, name, type.returnType());
                    case "putfield" -> TRUSTED.findSetter(c, name, type.parameterType(1));
                    case "getstatic" -> TRUSTED.findStaticGetter(c, name, type.returnType());
                    case "putstatic" -> TRUSTED.findStaticSetter(c, name, type.parameterType(0));
                    default -> throw new IllegalArgumentException(kind);
                };
        return new ConstantCallSite(mh.asType(type));
    }

    /**
     * As {@link #link}, for a call site that can't name the member's own types (a copy of a JDK class outside
     * {@code java.base} holding {@code jdk.internal.misc.Unsafe} as an {@code Object}): the member is found by
     * {@code descriptor}, its real one, and adapted to the call site's. {@code kind} may also be {@code new}: a
     * constructor, the call site returning the new object.
     */
    public static CallSite linkAs(
            MethodHandles.Lookup caller, String name, MethodType type, String kind, String owner, String descriptor)
            throws ReflectiveOperationException {
        if (TRUSTED == null) {
            throw new IllegalStateException("determino: no privileged lookup available for surrogate JDK classes");
        }
        ClassLoader loader = caller.lookupClass().getClassLoader();
        Class<?> c = Class.forName(owner.replace('/', '.'), false, loader);
        MethodType real = MethodType.fromMethodDescriptorString(descriptor, loader);
        MethodHandle mh =
                switch (kind) {
                    case "static" -> findStatic(c, name, real);
                    case "new" -> TRUSTED.findConstructor(c, real);
                    case "virtual" -> TRUSTED.findVirtual(c, name, real);
                        // Fields: descriptor is the access's own, as link gives it ("(Owner;)Type" for getfield, and so
                        // on).
                    case "getfield" -> TRUSTED.findGetter(c, name, real.returnType());
                    case "putfield" -> TRUSTED.findSetter(c, name, real.parameterType(1));
                    case "getstatic" -> TRUSTED.findStaticGetter(c, name, real.returnType());
                    case "putstatic" -> TRUSTED.findStaticSetter(c, name, real.parameterType(0));
                    default -> throw new IllegalArgumentException(kind);
                };
        return new ConstantCallSite(mh.asType(type));
    }

    /**
     * A static method, as {@code TRUSTED.findStatic} finds it, except {@code jdk.internal.util.Preconditions.checkIndex}
     * (int and long), linked to {@code checkIndex(int, int, BiFunction)} below and its long twin: the same check and the
     * same exception, by the JDK's own {@code outOfBoundsCheckIndex}.
     *
     * <p>HotSpot's C1 (JDK 21) makes {@code checkIndex} an intrinsic that, when the index is out of bounds,
     * deoptimizes to run the call again in the interpreter. Reached through a method handle (this call site's
     * {@code linkToStatic}), the state it deoptimizes to lacks the handle's trailing {@code MemberName}: the interpreter
     * then runs {@code linkToStatic} on a stack one argument short, and the JVM throws a wrong exception or crashes
     * (SIGSEGV in a {@code LambdaForm$DMH}, seen in the JSR-166 TCK's {@code Collection8Test} once the copy (not stepped inside) of
     * {@code java.util.Objects.checkIndex} was hot). The JDK's own callers call it directly, so never meet this.
     * Test: {@code BridgesTest}.
     */
    static MethodHandle findStatic(Class<?> c, String name, MethodType type) throws ReflectiveOperationException {
        if (c.getName().equals("jdk.internal.util.Preconditions") && name.equals("checkIndex")) {
            MethodHandle checked = checkIndex(c, type);
            if (checked != null) {
                return checked;
            }
        }
        return TRUSTED.findStatic(c, name, type);
    }

    private static MethodHandle checkIndex(Class<?> preconditions, MethodType type)
            throws ReflectiveOperationException {
        Class<?> index = type.returnType();
        if ((index != int.class && index != long.class)
                || !type.equals(MethodType.methodType(index, index, index, BiFunction.class))) {
            return null;
        }
        MethodHandle outOfBounds;
        try {
            outOfBounds = TRUSTED.findStatic(
                    preconditions,
                    "outOfBoundsCheckIndex",
                    MethodType.methodType(RuntimeException.class, BiFunction.class, index, index));
        } catch (NoSuchMethodException e) {
            return null; // Another JDK's Preconditions: linked as it is.
        }
        MethodHandle check = TRUSTED.findStatic(
                Bridges.class,
                "checkIndex",
                MethodType.methodType(index, index, index, BiFunction.class, MethodHandle.class));
        return MethodHandles.insertArguments(check, 3, outOfBounds);
    }

    /** {@code Preconditions.checkIndex(int, int, BiFunction)}'s check, not intrinsic ({@link #findStatic}). */
    private static int checkIndex(
            int index,
            int length,
            BiFunction<String, List<Number>, ? extends RuntimeException> oobef,
            MethodHandle outOfBounds) {
        if (index < 0 || index >= length) {
            throw outOfBounds(outOfBounds, oobef, index, length);
        }
        return index;
    }

    /** {@code Preconditions.checkIndex(long, long, BiFunction)}'s check, not intrinsic ({@link #findStatic}). */
    private static long checkIndex(
            long index,
            long length,
            BiFunction<String, List<Number>, ? extends RuntimeException> oobef,
            MethodHandle outOfBounds) {
        if (index < 0 || index >= length) {
            throw outOfBounds(outOfBounds, oobef, index, length);
        }
        return index;
    }

    private static RuntimeException outOfBounds(
            MethodHandle outOfBounds, BiFunction<?, ?, ?> oobef, Object index, Object length) {
        try {
            return (RuntimeException) outOfBounds.invoke(oobef, index, length);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }
}

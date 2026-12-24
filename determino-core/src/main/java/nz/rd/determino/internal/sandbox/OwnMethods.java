package nz.rd.determino.internal.sandbox;

import java.lang.invoke.CallSite;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.lang.reflect.UndeclaredThrowableException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;

/**
 * Calls of a JDK type's method that takes or returns a class the sandbox has inside, as {@code
 * java.sql.Connection.setNetworkTimeout(Executor, int)} with {@code java.util.concurrent} inside. The JDK's type has the
 * method with the JDK's class, and a class of the program's that implements it, with the sandbox's. So the method is
 * found by the object it is called on: the program's own, or a proxy of the program's, whose handler gets the call as
 * from the proxy. On an object of the JDK's own the run ends, by name.
 */
public final class OwnMethods {
    static final Handle LINK = new Handle(
            Opcodes.H_INVOKESTATIC,
            "nz/rd/determino/internal/sandbox/OwnMethods",
            "link",
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/String;)Ljava/lang/invoke/CallSite;",
            false);

    private final String name;
    /** The call's: the JDK's type it names, then the arguments. */
    private final MethodType type;
    /** What the run ends with, on an object of the JDK's own. */
    private final String refusal;

    private final Map<Class<?>, MethodHandle> found = new ConcurrentHashMap<>();

    private OwnMethods(String name, MethodType type, String refusal) {
        this.name = name;
        this.type = type;
        this.refusal = refusal;
    }

    /** Bootstrap method. */
    public static CallSite link(MethodHandles.Lookup caller, String name, MethodType type, String refusal)
            throws ReflectiveOperationException {
        MethodHandle find = MethodHandles.lookup()
                .findVirtual(OwnMethods.class, "find", MethodType.methodType(MethodHandle.class, Object.class))
                .bindTo(new OwnMethods(name, type, refusal))
                .asType(MethodType.methodType(MethodHandle.class, type.parameterType(0)));
        return new ConstantCallSite(MethodHandles.foldArguments(MethodHandles.exactInvoker(type), find));
    }

    private MethodHandle find(Object receiver) {
        if (receiver == null) {
            throw new NullPointerException("Cannot invoke \"" + type.parameterType(0).getName() + "." + name + "("
                    + String.join(", ", type.parameterList().stream().skip(1).map(c -> jdkName(c.getTypeName())).toList())
                    + ")\"");
        }
        MethodHandle h = found.get(receiver.getClass());
        if (h == null) {
            h = in(receiver.getClass());
            found.put(receiver.getClass(), h);
        }
        return h;
    }

    private MethodHandle in(Class<?> c) {
        try {
            if (Proxy.isProxyClass(c)) {
                return MethodHandles.lookup()
                        .findStatic(
                                OwnMethods.class,
                                "byHandler",
                                MethodType.methodType(Object.class, Method.class, Object.class, Object[].class))
                        .bindTo(declared())
                        .asCollector(Object[].class, type.parameterCount() - 1)
                        .asType(type);
            }
            return Rt.TRUSTED.findVirtual(c, name, type.dropParameterTypes(0, 1)).asType(type);
        } catch (ReflectiveOperationException e) {
            Rt.unsupported(refusal);
            throw new AssertionError(e); // Not reached: the run has ended.
        }
    }

    /** The JDK's method: what the proxy's handler is told was called. */
    private Method declared() throws NoSuchMethodException {
        for (Method m : type.parameterType(0).getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == type.parameterCount() - 1) {
                boolean same = true;
                for (int i = 0; i < m.getParameterCount(); i++) {
                    same &= m.getParameterTypes()[i].getName().equals(jdkName(type.parameterType(i + 1).getName()));
                }
                if (same) {
                    return m;
                }
            }
        }
        throw new NoSuchMethodException(name);
    }

    private static String jdkName(String name) {
        return name.replace(Program.SURROGATE.replace('/', '.'), "");
    }

    /** As the proxy's own method does. */
    private static Object byHandler(Method m, Object proxy, Object[] args) throws Throwable {
        InvocationHandler handler = Proxy.getInvocationHandler(proxy);
        try {
            return handler.invoke(proxy, m, args.length == 0 ? null : args);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            for (Class<?> declared : m.getExceptionTypes()) {
                if (declared.isInstance(e)) {
                    throw e;
                }
            }
            throw new UndeclaredThrowableException(e);
        }
    }
}

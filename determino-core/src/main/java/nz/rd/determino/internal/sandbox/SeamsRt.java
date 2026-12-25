package nz.rd.determino.internal.sandbox;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * Values crossing a seam ({@link Seams}): between the run's copies of the JDK's classes and the JDK's code outside,
 * which takes and returns its own. A value of the run's goes out as the host's, and back as itself; a value of the
 * host's comes in as the run's, and goes back out as itself. An interface crosses as a proxy that makes each call on
 * the value, its arguments and result crossing in turn ({@link SeamProxy}), the same proxy each time in a run; an
 * enum constant as the constant of the same name; an {@code Optional} as one of the same value; the host's own
 * {@code Set.of} and {@code Map.of}, whose order the host JVM salts, as the run's, with the run's order. A class of
 * collections or maps ({@code ArrayList}, {@code Vector}, {@code Hashtable}) crosses as a new one of the other side
 * holding the same elements: a copy, which the two sides don't share. Anything else can't cross where a type of the
 * group is asked for, and says so; where any object may go, it goes as it is.
 */
public final class SeamsRt {
    private SeamsRt() {}

    /** {@code v}, of the run's, as the host's {@code hostType}: from a call or field write of the run's code. */
    public static Object toHost(Object v, Class<?> hostType) {
        if (v == null || hostType != Object.class && hostType.isInstance(v)) {
            return v;
        }
        if (hostOf(v) instanceof Object h && h != v && hostType.isInstance(h)) {
            return h;
        }
        Class<?> c = v.getClass();
        if (v instanceof Enum<?> e && Program.isCopy(e.getDeclaringClass())) {
            return constant(host(e.getDeclaringClass()), e.name());
        }
        if (Program.isCopy(c) && c.getName().startsWith("java.util.Optional")) {
            return optional(v, host(c), SeamsRt::toHostErased);
        }
        if (hostType.isInterface() || hostType == Object.class) {
            Set<Class<?>> interfaces = new LinkedHashSet<>();
            for (Class<?> i : interfacesOf(c)) {
                if (Program.isCopy(i)) {
                    interfaces.add(host(i));
                }
            }
            if (!interfaces.isEmpty() || hostType != Object.class) {
                Class<?> wanted = hostType == Object.class ? null : hostType;
                return crossing(v, wanted, interfaces, loaderOf(v), new RunAsHost(v));
            }
        }
        if (hostType == Object.class) {
            return v; // Held for the run's code, which it comes back to (a collector's StringJoiner).
        }
        if (Program.isCopy(c) && hostType.isAssignableFrom(host(c))) {
            Class<?> kind = Map.class.isAssignableFrom(hostType) ? Map.class : Collection.class;
            Object copy = copied(hostType, kind, v, x -> toHost(x, kind));
            if (copy != null) {
                return copy;
            }
        }
        throw new IllegalArgumentException("determino: the run's " + c.getName()
                + " can't be passed to the JDK's code outside as its " + hostType.getName());
    }

    /**
     * {@code v}, of the host's, as the run's {@code runType} (a copy, by its defined name): from a call or field read
     * of the run's code.
     */
    public static Object toRun(Object v, Class<?> runType) {
        if (v == null || runType.isInstance(v)) {
            return v;
        }
        if (v instanceof SeamProxy p && p.handler instanceof RunAsHost h && runType.isInstance(h.value)) {
            return h.value;
        }
        if (!(Program.loaderOf(runType) instanceof Program.Loader loader)) {
            return v;
        }
        if (runType.isEnum()) {
            return constant(runType, ((Enum<?>) v).name());
        }
        if (runType.getName().startsWith("java.util.Optional")) {
            return optional(v, runType, x -> toRunErased(x, loader));
        }
        Object made = salted(v, loader);
        if (made != null) {
            return made;
        }
        if (runType.isInterface()) {
            return runProxy(v, runType, loader);
        }
        if (v instanceof java.util.Properties p && host(runType).isInstance(v)) {
            return table(p, loader);
        }
        if (host(runType).isInstance(v)) {
            Class<?> kind = run(Map.class.isAssignableFrom(host(runType)) ? Map.class : Collection.class, loader);
            Object copy = copied(runType, kind, v, x -> runProxy(x, kind, loader));
            if (copy != null) {
                return copy;
            }
        }
        throw new IllegalArgumentException("determino: the JDK's "
                + v.getClass().getName() + " can't come into the run as its " + runType.getName());
    }

    /**
     * {@code (T) v} in the run's code, {@code type} being the run's interface or a class outside that is one of the
     * group's interfaces to the JDK ({@code Seams}): the host's value that is the JDK's {@code T} as the run's
     * {@code T}, a proxy as the host's value it stands for where that is a {@code T}; anything else as it is, for the
     * cast to take or refuse.
     */
    public static Object cast(Object v, Class<?> type) {
        if (v == null || type.isInstance(v)) {
            return v;
        }
        Object host = hostOf(v);
        if (type.isInstance(host)) {
            return host;
        }
        return isRunsInterfaceToTheHost(host, type) ? toRun(host, type) : v;
    }

    /** {@code v instanceof T} in the run's code, as {@link #cast} would take it. */
    public static boolean isInstance(Object v, Class<?> type) {
        if (v == null) {
            return false;
        }
        Object host = hostOf(v);
        return type.isInstance(v) || type.isInstance(host) || isRunsInterfaceToTheHost(host, type);
    }

    /** Whether {@code type} is the run's copy of an interface the host's {@code v} implements. */
    private static boolean isRunsInterfaceToTheHost(Object v, Class<?> type) {
        return (type.isInterface() || v instanceof java.util.Properties)
                && Program.isCopy(type)
                && host(type).isInstance(v);
    }

    /** The host's value a proxy of the run's stands for ({@link #toRun}); anything else as it is. */
    static Object hostOf(Object v) {
        return v instanceof SeamProxy p && p.handler instanceof HostAsRun h
                ? h.value
                : v instanceof HostTable t ? t.determino$host() : v;
    }

    /**
     * What the program's {@code ObjectOutputStream.replaceObject} returns, to the JDK's stream: that takes it as it is,
     * and asks it no {@code writeReplace}. The run's own objects stay so, as a stream takes them.
     */
    public static Object toStream(Object v) {
        return hostOf(v);
    }

    /** The run's value a proxy of the host's stands for ({@link #toHost}); anything else as it is. */
    static Object runsOwn(Object v) {
        return v instanceof SeamProxy p && p.handler instanceof RunAsHost h ? h.value : v;
    }

    /** The value a proxy that crossed a seam stands for, either way; anything else as it is. */
    static Object crossedValue(Object v) {
        if (v instanceof SeamProxy p) {
            return p.handler instanceof HostAsRun h ? h.value : ((RunAsHost) p.handler).value;
        }
        return hostOf(v);
    }

    /** {@code v}, passed to the host's code where any object may go: a copy's value as the host's, anything else as it is. */
    public static Object toHostErased(Object v) {
        if (v == null) {
            return null;
        }
        Object host = hostOf(v);
        if (host != v) {
            return host;
        }
        return Program.isCopy(v.getClass()) ? toHost(v, Object.class) : v;
    }

    /**
     * {@code v}, returned as an object by the JDK's code outside to the program's class {@code caller}: one of a class
     * the run copies as the run's.
     */
    public static Object toRunErased(Object v, Class<?> caller) {
        return v != null && Program.loaderOf(caller) instanceof Program.Loader loader ? toRunErased(v, loader) : v;
    }

    /**
     * {@code v}, a JDK object of a class outside that implements interfaces the run copies, made by a copy in
     * {@code caller}: as those interfaces of the run's.
     */
    public static Object asRun(Object v, Class<?> caller) {
        return Program.loaderOf(caller) instanceof Program.Loader loader ? asRun(v, loader) : v;
    }

    /** {@link #asRun(Object, Class)}, for the run of {@code loader}. */
    static Object asRun(Object v, Program.Loader loader) {
        return v == null ? null : runProxy(v, null, loader);
    }

    /** {@code v}, come from the host's code where any object may: one of a class the run copies as the run's. */
    static Object toRunErased(Object v, Program.Loader loader) {
        if (v == null) {
            return null;
        }
        if (v instanceof SeamProxy p && p.handler instanceof RunAsHost h) {
            return h.value;
        }
        Class<?> c = v.getClass();
        if (c.getClassLoader() != null && c.getClassLoader() != ClassLoader.getPlatformClassLoader()
                || !loader.program().hasSurrogate(c.getName().replace('.', '/'))) {
            return v; // Not one of the JDK's classes the run copies.
        }
        if (v instanceof Enum<?> e) {
            return toRun(v, run(e.getDeclaringClass(), loader));
        }
        if (c.getName().startsWith("java.util.Optional")) {
            return toRun(v, run(c, loader));
        }
        Object made = salted(v, loader);
        return made != null ? made : runProxy(v, null, loader);
    }

    // Reflection and method handles on the JDK's code outside.

    /**
     * The method {@code m.invoke} in {@code from}'s code is to run: {@code m}, but {@code Thread.ofVirtual()} and the
     * others that {@link SiteRewriter} sends to the run's own builders are sent there by reflection too. Code built for
     * an older Java looks for them so. A method of the JDK's {@code Thread.Builder} (the class it got as {@code
     * ofVirtual}'s return type, say) is the run's. So are what the JVM keeps once, its clocks and its properties
     * ({@link JdkHooks}); and what is refused in a call is refused here.
     */
    public static Method invoked(Method m, Class<?> from) throws ReflectiveOperationException {
        if (m == null || !(Program.loaderOf(from) instanceof Program.Loader loader)) {
            return m;
        }
        Class<?> of = m.getDeclaringClass();
        if (of == Thread.class && SiteRewriter.THREAD_BUILDERS.contains(m.getName())) {
            of = Class.forName(SiteRewriter.BUILDERS.replace('/', '.'), true, loader);
        } else if (isJdksBuilder(of)) {
            of = run(of, loader);
        } else if (!nz.rd.determino.internal.jdk.JdkClasses.isJdk(of) && !Program.isCopy(of)) {
            return m;
        } else {
            Method hook = JdkHooks.of(m, from);
            if (hook != null) {
                return hook;
            }
            String refused = JdkRefusals.of(m, from);
            if (refused != null) {
                Rt.unsupported(refused);
            }
            return m;
        }
        return of.getMethod(m.getName(), m.getParameterTypes());
    }

    private static boolean isJdksBuilder(Class<?> c) {
        return c.getClassLoader() == null && c.getName().startsWith("java.lang.Thread$Builder");
    }

    /** A handle on a method that {@link #invoked} has another for, as one on that; null for any other. */
    private static java.lang.invoke.MethodHandle builderHandle(java.lang.invoke.MethodHandle h, Class<?> caller) {
        java.lang.invoke.MethodType type = h.type();
        if (type.returnType() != Thread.class
                && !isJdksBuilder(type.returnType())
                && (type.parameterCount() == 0 || !isJdksBuilder(type.parameterType(0)))) {
            return null;
        }
        try {
            Method m = java.lang.invoke.MethodHandles.lookup()
                    .revealDirect(h)
                    .reflectAs(Method.class, java.lang.invoke.MethodHandles.lookup());
            Method runs = invoked(m, caller);
            return runs == m
                    ? null
                    : java.lang.invoke.MethodHandles.publicLookup().unreflect(runs);
        } catch (IllegalArgumentException | ClassCastException e) {
            return null; // Not a direct handle (or not one we may see), or a constructor's.
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final java.lang.invoke.MethodHandle REFUSE;

    static {
        try {
            REFUSE = java.lang.invoke.MethodHandles.lookup()
                    .findStatic(
                            Rt.class, "unsupported", java.lang.invoke.MethodType.methodType(void.class, String.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * {@code h}, or where it is on a method of the JDK's that {@link #invoked} has a hook for or refuses, a handle that
     * does as that would: refused as it is called, not as it is looked up.
     */
    private static java.lang.invoke.MethodHandle hooked(java.lang.invoke.MethodHandle h, Class<?> from) {
        try {
            java.lang.reflect.Member called = java.lang.invoke.MethodHandles.lookup()
                    .revealDirect(h)
                    .reflectAs(java.lang.reflect.Member.class, java.lang.invoke.MethodHandles.lookup());
            Method hook = called instanceof Method m ? JdkHooks.of(m, from) : null;
            if (hook != null) {
                return java.lang.invoke.MethodHandles.lookup().unreflect(hook).asType(h.type());
            }
            java.lang.invoke.MethodHandle atomic = called instanceof Method m ? AtomicsRt.handle(h, m, from) : null;
            if (atomic != null) {
                HandlesRt.standsFor(atomic, h);
                return atomic;
            }
            String refused = called instanceof Method m
                    ? JdkRefusals.of(m, from)
                    : called instanceof java.lang.reflect.Constructor<?> c ? JdkRefusals.of(c) : null;
            return refused == null
                    ? h
                    : java.lang.invoke.MethodHandles.foldArguments(
                            h, java.lang.invoke.MethodHandles.insertArguments(REFUSE, 0, refused));
        } catch (IllegalArgumentException | ClassCastException e) {
            return h; // Not a direct handle, or not one we may see.
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * {@code m.invoke}'s receiver, for a method of a class outside: as the host's value of the method's class where
     * it is a proxy of one or the run's value of a type of the group; anything else as it is.
     */
    public static Object invokeReceiver(java.lang.reflect.Executable m, Object receiver) {
        return isOutside(m.getDeclaringClass()) ? toHostIfCan(receiver, m.getDeclaringClass()) : receiver;
    }

    /** The method that {@code m.invoke(receiver, args)} calls, all as they crossed: an atomic's operation is the run's own. */
    public static Method invokedNow(Method m, Object receiver, Object[] args, Class<?> caller) {
        return m != null && AtomicsRt.invocation(m, caller, receiver, args) != null ? AtomicsRt.INVOKED : m;
    }

    /** What {@link #invokedNow}'s method is given. */
    public static Object[] givenNow(Method m, Object receiver, Object[] args, Class<?> caller) {
        Object[] given = m == null ? null : AtomicsRt.invocation(m, caller, receiver, args);
        return given == null ? args : given;
    }

    /** {@link #invokeArguments(java.lang.reflect.Executable, Object[])} of {@code m.invoke}: a hook takes the receiver of an instance method first. */
    public static Object[] invokeArguments(java.lang.reflect.Executable m, Object receiver, Object[] args) {
        if (m instanceof Method hook
                && JdkHooks.isHook(hook)
                && m.getParameterCount() == (args == null ? 0 : args.length) + 1) {
            Object[] all = new Object[m.getParameterCount()];
            all[0] = java.util.Objects.requireNonNull(receiver);
            if (args != null) {
                System.arraycopy(args, 0, all, 1, args.length);
            }
            args = all;
        }
        return invokeArguments(m, args);
    }

    /**
     * {@code m.invoke}'s or {@code newInstance}'s arguments, for a method or constructor of a class outside: each as
     * the host's value of its parameter's type, as a call the run's code names crosses ({@link Seams}). The
     * program's own array stays as it was.
     */
    public static Object[] invokeArguments(java.lang.reflect.Executable m, Object[] args) {
        if (args == null || !isOutside(m.getDeclaringClass())) {
            return args;
        }
        CrossingsRt.arrays();
        Class<?>[] types = m.getParameterTypes();
        Object[] out = null;
        for (int i = 0; i < args.length && i < types.length; i++) {
            Object crossed = types[i] == Object.class ? toHostErased(args[i]) : toHostIfCan(args[i], types[i]);
            if (crossed != args[i]) {
                if (out == null) {
                    out = args.clone();
                }
                out[i] = crossed;
            }
        }
        return out == null ? args : out;
    }

    /** {@code v} as the host's {@code type} if it crosses as one; else as it is, for the JDK's code to refuse. */
    private static Object toHostIfCan(Object v, Class<?> type) {
        if (v == null || type.isPrimitive() || type.isInstance(v)) {
            return v;
        }
        try {
            return toHost(v, type);
        } catch (IllegalArgumentException e) {
            return v;
        }
    }

    /** Whether a class is the host's, outside the run: not the program's, nor a copy. */
    private static boolean isOutside(Class<?> c) {
        return !(Program.loaderOf(c) instanceof Program.Loader);
    }

    /**
     * {@code types} as a class outside declares them: each run's copy as the host's class. For the program's
     * {@code getMethod} of a class outside, named by the run's types.
     */
    public static Class<?>[] hostTypes(Class<?>[] types) {
        CrossingsRt.arrays();
        Class<?>[] out = types.clone();
        for (int i = 0; i < out.length; i++) {
            out[i] = out[i] == null ? null : host(out[i]);
        }
        return out;
    }

    /**
     * The type a {@code Lookup.findVirtual}, {@code findStatic} or {@code findConstructor} on {@code refc} asks for:
     * where {@code refc} is outside, each run's copy in it as the host's class, which the class outside declares.
     * {@link #runHandle} makes the handle found take and give the run's again.
     */
    public static java.lang.invoke.MethodType hostType(Class<?> refc, java.lang.invoke.MethodType type) {
        if (!isOutside(refc)) {
            return type;
        }
        java.lang.invoke.MethodType out = type.changeReturnType(host(type.returnType()));
        for (int i = 0; i < out.parameterCount(); i++) {
            out = out.changeParameterType(i, host(out.parameterType(i)));
        }
        return out;
    }

    /**
     * A handle the program's {@code caller} got from a {@code Lookup}: if it takes or gives the host's classes that
     * the run copies (a method outside), one that takes and gives the run's, each value crossing as a call the run's
     * code names does; any other as it is.
     */
    public static java.lang.invoke.MethodHandle runHandle(java.lang.invoke.MethodHandle h, Class<?> caller) {
        if (h == null || !(Program.loaderOf(caller) instanceof Program.Loader loader)) {
            return h;
        }
        java.lang.invoke.MethodType type = h.type();
        if (type.equals(NO_ARGUMENTS)) {
            return fenceHandle(h);
        }
        java.lang.invoke.MethodHandle builder = builderHandle(h, caller);
        if (builder != null) {
            return builder;
        }
        h = hooked(h, caller);
        for (int i = 0; i < type.parameterCount(); i++) {
            Class<?> p = type.parameterType(i);
            Class<?> r = run(p, loader);
            if (r != p) {
                h = java.lang.invoke.MethodHandles.filterArguments(
                        h,
                        i,
                        java.lang.invoke.MethodHandles.insertArguments(TO_HOST, 1, p)
                                .asType(java.lang.invoke.MethodType.methodType(p, r)));
            }
        }
        Class<?> ret = type.returnType();
        Class<?> r = run(ret, loader);
        if (r != ret) {
            h = java.lang.invoke.MethodHandles.filterReturnValue(
                    h,
                    java.lang.invoke.MethodHandles.insertArguments(TO_RUN, 1, r)
                            .asType(java.lang.invoke.MethodType.methodType(r, ret)));
        }
        return h;
    }

    private static final java.lang.invoke.MethodType NO_ARGUMENTS = java.lang.invoke.MethodType.methodType(void.class);

    /** {@code VarHandle}'s static fences, by name, as handles on the sandbox's own ({@link AtomicsRt#varHandleFence}). */
    private static final Map<String, java.lang.invoke.MethodHandle> FENCES = new java.util.HashMap<>();

    /** A handle on one of {@code VarHandle}'s fences as the run's own; any other as it is. */
    private static java.lang.invoke.MethodHandle fenceHandle(java.lang.invoke.MethodHandle h) {
        try {
            java.lang.invoke.MethodHandleInfo info =
                    java.lang.invoke.MethodHandles.lookup().revealDirect(h);
            return info.getDeclaringClass() == java.lang.invoke.VarHandle.class
                    ? FENCES.getOrDefault(info.getName(), h)
                    : h;
        } catch (IllegalArgumentException e) {
            return h; // Not a direct handle (or not one we may see): not the JDK's method.
        }
    }

    /** Whether a handle the program calls is a fence ({@link #fenceHandle}), whose step is its own. */
    static boolean isFence(java.lang.invoke.MethodHandle h) {
        for (java.lang.invoke.MethodHandle fence : FENCES.values()) {
            if (fence == h) {
                return true;
            }
        }
        return false;
    }

    private static final java.lang.invoke.MethodHandle TO_HOST, TO_RUN;

    static {
        java.lang.invoke.MethodType crossing =
                java.lang.invoke.MethodType.methodType(Object.class, Object.class, Class.class);
        try {
            TO_HOST = java.lang.invoke.MethodHandles.lookup().findStatic(SeamsRt.class, "toHost", crossing);
            TO_RUN = java.lang.invoke.MethodHandles.lookup().findStatic(SeamsRt.class, "toRun", crossing);
            java.lang.invoke.MethodHandle fence = java.lang.invoke.MethodHandles.lookup()
                    .findStatic(
                            AtomicsRt.class,
                            "varHandleFence",
                            java.lang.invoke.MethodType.methodType(void.class, String.class));
            for (String name :
                    new String[] {"fullFence", "acquireFence", "releaseFence", "loadLoadFence", "storeStoreFence"}) {
                FENCES.put(name, java.lang.invoke.MethodHandles.insertArguments(fence, 0, name));
            }
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    // Proxies.

    /** A run's object as the host's interfaces: each call made on the run's object. */
    private record RunAsHost(Object value) implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method m, Object[] args) throws Throwable {
            if (m.getDeclaringClass() == Object.class) {
                return objectMethod(value, m, args, SeamsRt::toRunOf);
            }
            Program.Loader loader = loaderOf(value);
            Class<?>[] hostParams = m.getParameterTypes();
            Class<?>[] runParams = new Class<?>[hostParams.length];
            Object[] runArgs = new Object[hostParams.length];
            for (int i = 0; i < hostParams.length; i++) {
                runParams[i] = run(hostParams[i], loader);
                runArgs[i] = hostParams[i] == Object.class
                        ? toRunErased(args[i], loader)
                        : hostParams[i].isPrimitive() ? args[i] : toRun(args[i], runParams[i]);
            }
            Method target = run(m.getDeclaringClass(), loader).getMethod(m.getName(), runParams);
            Object r = call(target, value, runArgs);
            Class<?> ret = m.getReturnType();
            return ret == Object.class ? toHostErased(r) : ret.isPrimitive() ? r : toHost(r, ret);
        }
    }

    /** A host's object as the run's interfaces: each call made on the host's object. */
    private record HostAsRun(Object value, Program.Loader loader) implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method m, Object[] args) throws Throwable {
            if (m.getDeclaringClass() == Object.class) {
                return objectMethod(value, m, args, SeamsRt::toHostErased);
            }
            Class<?>[] runParams = m.getParameterTypes();
            Class<?>[] hostParams = new Class<?>[runParams.length];
            Object[] hostArgs = new Object[runParams.length];
            for (int i = 0; i < runParams.length; i++) {
                hostParams[i] = Program.isCopy(runParams[i]) ? host(runParams[i]) : runParams[i];
                hostArgs[i] = runParams[i] == Object.class
                        ? toHostErased(args[i])
                        : runParams[i].isPrimitive() ? args[i] : toHost(args[i], hostParams[i]);
            }
            Method target = host(m.getDeclaringClass()).getMethod(m.getName(), hostParams);
            Object r = call(target, value, hostArgs);
            Class<?> ret = m.getReturnType();
            return ret == Object.class ? toRunErased(r, loader) : ret.isPrimitive() ? r : toRun(r, ret);
        }
    }

    /** {@code equals}, {@code hashCode} and {@code toString} of a proxy: the value's own. */
    private static Object objectMethod(
            Object target, Method m, Object[] args, java.util.function.Function<Object, Object> other)
            throws Throwable {
        return switch (m.getName()) {
            case "equals" -> target.equals(other.apply(args[0]));
            case "hashCode" -> SeedsRt.hashCode(target);
            default -> call(m, target, args);
        };
    }

    /** {@code v} as the run's, from a run proxy's {@code equals}: the other value may be either side's. */
    private static Object toRunOf(Object v) {
        return v instanceof SeamProxy p && p.handler instanceof RunAsHost h ? h.value : v;
    }

    private static Object call(Method m, Object target, Object[] args) throws Throwable {
        try {
            return m.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    /**
     * The proxies of one run's values and the host's: one for each value, the same each time it crosses, so that
     * {@code ==} holds between two crossings. Held weakly, the values and the proxies: a proxy made again for a value
     * whose last one was collected can't be told from it (its identity hash is the value's).
     */
    static final class Crossed {
        /** Held as long as the run: made by the run's own steps, which mustn't depend on the host's collector. */
        private final WeakIdentityMap<Object> tables = new WeakIdentityMap<>();

        private final WeakIdentityMap<WeakReference<SeamProxy>> hostAsRun = new WeakIdentityMap<>();
        private final WeakIdentityMap<WeakReference<SeamProxy>> runAsHost = new WeakIdentityMap<>();
    }

    /**
     * The proxy {@code v} crosses as: the run's one for it, if it is a {@code wanted} (null: any); otherwise a new one
     * of {@code interfaces} (and of {@code wanted}, if none of them is one), in {@code loader}, handled by
     * {@code handler}.
     */
    private static SeamProxy crossing(
            Object v, Class<?> wanted, Set<Class<?>> interfaces, Program.Loader loader, InvocationHandler handler) {
        nz.rd.determino.internal.engine.Ctx c = nz.rd.determino.internal.engine.Engine.current();
        if (c == null) {
            return proxy(wanted, interfaces, loader, handler);
        }
        Crossed crossed = Machine.of(c).crossed;
        synchronized (crossed) {
            WeakIdentityMap<WeakReference<SeamProxy>> made =
                    handler instanceof HostAsRun ? crossed.hostAsRun : crossed.runAsHost;
            WeakReference<SeamProxy> ref = made.get(v);
            SeamProxy p = ref == null ? null : ref.get();
            if (p == null || wanted != null && !wanted.isInstance(p)) {
                p = proxy(wanted, interfaces, loader, handler);
                made.put(v, new WeakReference<>(p));
            }
            return p;
        }
    }

    private static SeamProxy proxy(
            Class<?> wanted, Set<Class<?>> interfaces, Program.Loader loader, InvocationHandler handler) {
        List<Class<?>> all = new ArrayList<>(interfaces);
        if (wanted != null && all.stream().noneMatch(wanted::isAssignableFrom)) {
            all.add(0, wanted);
        }
        return SeamProxy.maker(loader, List.copyOf(all)).make(handler);
    }

    /** A proxy of the run's {@code type} (and of the run's copies of each interface {@code v} has) on the host's {@code v}. */
    private static Object runProxy(Object v, Class<?> type, Program.Loader loader) {
        Set<Class<?>> interfaces = new LinkedHashSet<>();
        for (Class<?> i : interfacesOf(v.getClass())) {
            if (loader.program().hasSurrogate(i.getName().replace('.', '/'))) {
                interfaces.add(run(i, loader));
            }
        }
        if (interfaces.isEmpty() && type == null) {
            throw new IllegalArgumentException(
                    "determino: the JDK's " + v.getClass().getName() + " can't come into the run");
        }
        if (v instanceof java.io.Serializable) {
            interfaces.add(java.io.Serializable.class); // SeamProxy.writeReplace: a stream takes the value itself.
        }
        return crossing(v, type, interfaces, loader, new HostAsRun(v, loader));
    }

    /** The run's {@code Hashtable} that stands for {@code p}: the same each time in a run. */
    private static Object table(java.util.Properties p, Program.Loader loader) {
        nz.rd.determino.internal.engine.Ctx c = nz.rd.determino.internal.engine.Engine.current();
        Crossed crossed = c == null ? null : Machine.of(c).crossed;
        if (crossed != null) {
            synchronized (crossed) {
                Object made = crossed.tables.get(p);
                if (made != null) {
                    return made;
                }
            }
        }
        Object t;
        try {
            t = loader.loadClass("nz.rd.determino.internal.guest.PropertiesTable")
                    .getConstructor(java.util.Properties.class)
                    .newInstance(p);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        if (crossed != null) {
            synchronized (crossed) {
                Object other = crossed.tables.get(p); // Another thread's, made meanwhile.
                if (other != null) {
                    return other;
                }
                crossed.tables.put(p, t);
            }
        }
        return t;
    }

    // Values.

    /**
     * A new {@code type}, a class of collections or maps of one side, holding what {@code v} of the other side holds:
     * made by the class's own constructor from a collection or map of its side ({@code kind}), given {@code v} as one
     * ({@code view}). Null if {@code type} is no {@code kind} or has no such constructor.
     */
    private static Object copied(Class<?> type, Class<?> kind, Object v, UnaryOperator<Object> view) {
        if (!kind.isAssignableFrom(type) || Modifier.isAbstract(type.getModifiers())) {
            return null;
        }
        Constructor<?> make;
        try {
            make = type.getConstructor(kind);
        } catch (NoSuchMethodException e) {
            return null;
        }
        try {
            return make.newInstance(view.apply(v));
        } catch (InvocationTargetException e) {
            throw new IllegalStateException(e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object constant(Class<?> enumType, String name) {
        for (Object c : enumType.getEnumConstants()) {
            if (((Enum<?>) c).name().equals(name)) {
                return c;
            }
        }
        throw new IllegalArgumentException(enumType.getName() + "." + name);
    }

    /** An {@code Optional} (or its int, long or double kin) as one of class {@code to}, its value crossing as {@code value} says. */
    private static Object optional(Object v, Class<?> to, java.util.function.UnaryOperator<Object> value) {
        try {
            if (!(boolean) v.getClass().getMethod("isPresent").invoke(v)) {
                return to.getMethod("empty").invoke(null);
            }
            String get =
                    switch (to.getSimpleName()) {
                        case "OptionalInt" -> "getAsInt";
                        case "OptionalLong" -> "getAsLong";
                        case "OptionalDouble" -> "getAsDouble";
                        default -> "get";
                    };
            Object x = v.getClass().getMethod(get).invoke(v);
            Method of = get.equals("get") ? to.getMethod("of", Object.class) : null;
            if (of != null) {
                return of.invoke(null, value.apply(x));
            }
            for (Method m : to.getMethods()) {
                if (m.getName().equals("of") && m.getParameterCount() == 1) {
                    return m.invoke(null, x);
                }
            }
            throw new IllegalStateException(to.getName());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The host's own {@code Set.of} or {@code Map.of} (iterating in an order the host JVM salts) as the run's own of
     * the same elements, iterating in the run's order; null if {@code v} isn't one.
     */
    private static Object salted(Object v, Program.Loader loader) {
        if (!nz.rd.determino.internal.jdk.Immutables.salted(v)) {
            return null;
        }
        nz.rd.determino.internal.engine.Ctx c = nz.rd.determino.internal.engine.Engine.current();
        // The same one each time in a run, as the host's own is the same object each time.
        return c == null ? runSalted(v, loader) : Machine.of(c).seeds.fromHost(v, x -> runSalted(x, loader));
    }

    private static Object runSalted(Object v, Program.Loader loader) {
        try {
            // Made in an order fixed by the elements: the host's own is salted, and the order elements go into a
            // Set.of decides where those that collide end up.
            if (v instanceof Set<?> s) {
                Object[] elements = s.toArray();
                nz.rd.determino.internal.jdk.Immutables.sort(elements, SeedsRt::hashCode);
                for (int i = 0; i < elements.length; i++) {
                    elements[i] = toRunErased(elements[i], loader);
                }
                return run(Set.class, loader).getMethod("of", Object[].class).invoke(null, (Object) elements);
            }
            Map<?, ?> m = (Map<?, ?>) v;
            Class<?> map = run(Map.class, loader);
            Method entry = map.getMethod("entry", Object.class, Object.class);
            Object[] keys = m.keySet().toArray();
            nz.rd.determino.internal.jdk.Immutables.sort(keys, SeedsRt::hashCode);
            Object entries = java.lang.reflect.Array.newInstance(run(Map.Entry.class, loader), keys.length);
            for (int i = 0; i < keys.length; i++) {
                java.lang.reflect.Array.set(
                        entries,
                        i,
                        entry.invoke(null, toRunErased(keys[i], loader), toRunErased(m.get(keys[i]), loader)));
            }
            return map.getMethod("ofEntries", entries.getClass()).invoke(null, entries);
        } catch (InvocationTargetException e) {
            throw new IllegalStateException(e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    // Classes.

    /** The host's class of a copy (by its defined name); any other class as it is. */
    static Class<?> host(Class<?> c) {
        String n = Program.definedName(c);
        if (!n.startsWith(Program.SURROGATE_BINARY)) {
            return c;
        }
        try {
            return Class.forName(
                    n.substring(Program.SURROGATE_BINARY.length()), false, ClassLoader.getPlatformClassLoader());
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The run's copy of a host's class, if {@code loader}'s program copies it; else the class as it is. */
    static Class<?> run(Class<?> c, Program.Loader loader) {
        if (c.isPrimitive()
                || c.isArray()
                || !loader.program().hasSurrogate(c.getName().replace('.', '/'))) {
            return c;
        }
        try {
            return Class.forName(Program.SURROGATE_BINARY + c.getName(), false, loader);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The run's loader a run's value belongs to (a copy's, or the program's class that made a lambda). */
    private static Program.Loader loaderOf(Object run) {
        for (Class<?> i : interfacesOf(run.getClass())) {
            if (Program.loaderOf(i) instanceof Program.Loader l) {
                return l;
            }
        }
        if (Program.loaderOf(run.getClass()) instanceof Program.Loader l) {
            return l;
        }
        throw new IllegalStateException(
                "determino: no run's loader for " + run.getClass().getName());
    }

    /**
     * Every public interface {@code c} has, its superclasses' and superinterfaces' included, in a stable order: what
     * a proxy for one of its objects may be.
     */
    private static Set<Class<?>> interfacesOf(Class<?> c) {
        Set<Class<?>> out = new LinkedHashSet<>();
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            for (Class<?> i : k.getInterfaces()) {
                addWithSupers(i, out);
            }
        }
        out.removeIf(i -> !java.lang.reflect.Modifier.isPublic(i.getModifiers()));
        return out;
    }

    private static void addWithSupers(Class<?> i, Set<Class<?>> out) {
        if (out.add(i)) {
            for (Class<?> s : i.getInterfaces()) {
                addWithSupers(s, out);
            }
        }
    }
}

package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Rt.TRUSTED;
import static nz.rd.determino.internal.sandbox.Rt.trustedLookup;

/**
 * Hooks for what the JDK links by a class's name, where the class is a copy of a JDK class: lambdas and proxies that
 * name a copy, which must show its surrogate name meanwhile ({@link Program#asDefined}); and a copy's caller class and
 * private lookups, as the original had them inside java.base.
 */
public final class LinkageRt {
    private LinkageRt() {}

    /**
     * The number of the lambda this thread is linking ({@link Lambdas#nameLambdas}), for {@link #nameLambda};
     * null when it links none of a run's.
     */
    private static final ThreadLocal<Integer> LINKING = new ThreadLocal<>();

    /**
     * A lambda's hidden class, as the JDK made it. Its name carries an address ({@code Owner$$Lambda/0x...}), which
     * differs from one class loader to the next: two scenarios of one program, or one program on two machines,
     * printed a lambda's class name differently, in output that prints one and in every stack trace that passes
     * through one, so a failure replayed elsewhere showed another name than the failure. Named here for the run, on
     * the class's way out of the JDK's factory (the host agent's hook): {@code Owner$$Lambda$n}, {@code n} its call
     * site's number in the owner's class ({@link Lambdas#nameLambdas}), whichever run links it first.
     *
     * <p>Called for every lambda the host JVM makes. Only one the run's linkage is making on this thread, of a class
     * a run's loader defined (a lambda's hidden class is its owner's loader's), is named, and nothing here loads a
     * class: this runs while the JVM is linking the lambda, and a class the lambda's body names loaded here too would
     * be defined twice ("loader 'app' attempted duplicate class definition"). {@link #warm} loads what it uses.
     */
    public static Class<?> nameLambda(Class<?> c) {
        Integer n = LINKING.get();
        if (n == null || c == null || !(Program.loaderOf(c) instanceof Program.Loader)) {
            return c; // Not the run's: the JDK's own lambdas, made while the factory makes the run's, among them.
        }
        String name = c.getName();
        int at = name.indexOf("$$Lambda");
        if (at > 0) {
            LINKING.remove();
            Program.show(
                    c,
                    new StringBuilder(at + 20)
                            .append(name, 0, at)
                            .append("$$Lambda$")
                            .append(n.intValue())
                            .toString());
        }
        return c;
    }

    /** Loads what {@link #nameLambda} uses, before any run does (the agent's install calls it, on the host's thread). */
    public static void warm() {
        nameLambda(LinkageRt.class);
        Program.Loader.class.getName();
    }

    /** Links a lambda of the run's, numbered {@code n} in its class: {@link #nameLambda} names its class. */
    private static java.lang.invoke.CallSite named(int n, Linking linking)
            throws java.lang.invoke.LambdaConversionException {
        LINKING.set(n);
        try {
            return linking.link();
        } finally {
            LINKING.remove();
        }
    }

    @FunctionalInterface
    private interface Linking {
        java.lang.invoke.CallSite link() throws java.lang.invoke.LambdaConversionException;
    }

    /** {@code LambdaMetafactory.metafactory}, for a lambda of the program's: numbered {@code n} in its class. */
    public static java.lang.invoke.CallSite namedMetafactory(
            java.lang.invoke.MethodHandles.Lookup caller,
            String name,
            java.lang.invoke.MethodType factoryType,
            java.lang.invoke.MethodType interfaceType,
            java.lang.invoke.MethodHandle implementation,
            java.lang.invoke.MethodType dynamicType,
            int n)
            throws java.lang.invoke.LambdaConversionException {
        return named(
                n,
                () -> java.lang.invoke.LambdaMetafactory.metafactory(
                        caller, name, factoryType, interfaceType, implementation, dynamicType));
    }

    /** {@code LambdaMetafactory.altMetafactory}, as {@link #namedMetafactory}: the number is the last argument. */
    public static java.lang.invoke.CallSite namedAltMetafactory(
            java.lang.invoke.MethodHandles.Lookup caller,
            String name,
            java.lang.invoke.MethodType factoryType,
            Object... args)
            throws java.lang.invoke.LambdaConversionException {
        Object[] given = java.util.Arrays.copyOf(args, args.length - 1);
        return named(
                (Integer) args[args.length - 1],
                () -> java.lang.invoke.LambdaMetafactory.altMetafactory(caller, name, factoryType, given));
    }

    /** {@link #metafactory}, numbered {@code n} in its class. */
    public static java.lang.invoke.CallSite copyMetafactory(
            java.lang.invoke.MethodHandles.Lookup caller,
            String name,
            java.lang.invoke.MethodType factoryType,
            java.lang.invoke.MethodType interfaceType,
            java.lang.invoke.MethodHandle implementation,
            java.lang.invoke.MethodType dynamicType,
            int n)
            throws java.lang.invoke.LambdaConversionException {
        return named(n, () -> metafactory(caller, name, factoryType, interfaceType, implementation, dynamicType));
    }

    /** {@link #altMetafactory}, numbered as {@link #namedAltMetafactory}. */
    public static java.lang.invoke.CallSite copyAltMetafactory(
            java.lang.invoke.MethodHandles.Lookup caller,
            String name,
            java.lang.invoke.MethodType factoryType,
            Object... args)
            throws java.lang.invoke.LambdaConversionException {
        Object[] given = java.util.Arrays.copyOf(args, args.length - 1);
        return named((Integer) args[args.length - 1], () -> altMetafactory(caller, name, factoryType, given));
    }

    /**
     * {@code LambdaMetafactory.metafactory}, for a lambda or method reference whose class, or a type it names, is a
     * copy of a JDK class ({@link Lambdas#copiesLambdas}): the JDK's factory writes each class's
     * {@code getName} into the lambda's class, which for a copy is the JDK class's, and the JVM would then link the
     * JDK's own class. It runs with the copies showing their surrogate names ({@link Program#asDefined}).
     */
    public static java.lang.invoke.CallSite metafactory(
            java.lang.invoke.MethodHandles.Lookup caller,
            String name,
            java.lang.invoke.MethodType factoryType,
            java.lang.invoke.MethodType interfaceType,
            java.lang.invoke.MethodHandle implementation,
            java.lang.invoke.MethodType dynamicType)
            throws java.lang.invoke.LambdaConversionException {
        java.util.List<java.lang.invoke.MethodType> types = new java.util.ArrayList<>(
                java.util.List.of(factoryType, interfaceType, dynamicType, implementation.type()));
        return Program.asDefined(lambdaClasses(caller, implementation, types, java.util.List.of()), () -> {
            forgetDescriptors(types);
            return java.lang.invoke.LambdaMetafactory.metafactory(
                    caller, name, factoryType, interfaceType, implementation, dynamicType);
        });
    }

    /** {@code LambdaMetafactory.altMetafactory} (serializable lambdas, markers, bridges), as {@link #metafactory}. */
    public static java.lang.invoke.CallSite altMetafactory(
            java.lang.invoke.MethodHandles.Lookup caller,
            String name,
            java.lang.invoke.MethodType factoryType,
            Object... args)
            throws java.lang.invoke.LambdaConversionException {
        java.util.List<java.lang.invoke.MethodType> types = new java.util.ArrayList<>();
        types.add(factoryType);
        java.util.List<Class<?>> classes = new java.util.ArrayList<>();
        java.lang.invoke.MethodHandle implementation = null;
        for (Object a : args) {
            if (a instanceof java.lang.invoke.MethodType t) {
                types.add(t);
            } else if (a instanceof Class<?> k) {
                classes.add(k);
            } else if (a instanceof java.lang.invoke.MethodHandle h && implementation == null) {
                implementation = h;
                types.add(h.type());
            }
        }
        java.lang.invoke.MethodHandle impl = implementation;
        return Program.asDefined(lambdaClasses(caller, impl, types, classes), () -> {
            forgetDescriptors(types);
            return java.lang.invoke.LambdaMetafactory.altMetafactory(caller, name, factoryType, args);
        });
    }

    /** {@code JavaLangAccess.getEnumConstantsShared}, for a copy, whose {@code JavaLangAccess} is null; null if not an enum. */
    public static Enum<?>[] enumConstants(Object access, Class<?> type) {
        return (Enum<?>[]) type.getEnumConstants();
    }

    /** {@code JavaLangAccess.join}, for a copy: the first {@code size} of the elements. */
    public static String join(Object access, String prefix, String suffix, String delimiter, String[] elements, int size) {
        StringBuilder all = new StringBuilder(prefix);
        for (int i = 0; i < size; i++) {
            all.append(i == 0 ? "" : delimiter).append(elements[i]);
        }
        return all.append(suffix).toString();
    }

    /**
     * {@code SwitchBootstraps.typeSwitch}, where a label is a copy of a JDK class or an enum's constant ({@link
     * Lambdas#copiesSwitches}). The class JDK 25 makes for it asks {@code instanceof} each label's {@code getName}, and a
     * constant's enum is found by its name: with the JDK's names no copy would match, and the switch would go to its default.
     */
    public static java.lang.invoke.CallSite typeSwitch(
            java.lang.invoke.MethodHandles.Lookup caller,
            String name,
            java.lang.invoke.MethodType type,
            Object... labels) {
        Program.Loader run = Program.runsLoader(caller.lookupClass().getClassLoader());
        Object[] given = labels.clone();
        for (int i = 0; i < given.length; i++) {
            if (run != null && given[i] instanceof Enum.EnumDesc<?> constant) {
                String jdk = binaryName(constant.constantType());
                String loaded = run.program().loadNameIn(jdk);
                if (!loaded.equals(jdk)) {
                    given[i] = Enum.EnumDesc.of(java.lang.constant.ClassDesc.of(loaded), constant.constantName());
                }
            }
        }
        return Program.asDefined(
                switchClasses(caller, type, given),
                () -> java.lang.runtime.SwitchBootstraps.typeSwitch(caller, name, type, given));
    }

    /** {@code SwitchBootstraps.enumSwitch}, as {@link #typeSwitch}: its constants are of the enum switched on. */
    public static java.lang.invoke.CallSite enumSwitch(
            java.lang.invoke.MethodHandles.Lookup caller,
            String name,
            java.lang.invoke.MethodType type,
            Object... labels) {
        return Program.asDefined(
                switchClasses(caller, type, labels),
                () -> java.lang.runtime.SwitchBootstraps.enumSwitch(caller, name, type, labels));
    }

    private static java.util.List<Class<?>> switchClasses(
            java.lang.invoke.MethodHandles.Lookup caller, java.lang.invoke.MethodType type, Object[] labels) {
        java.util.List<Class<?>> classes = new java.util.ArrayList<>(type.parameterList());
        classes.add(caller.lookupClass());
        for (Object label : labels) {
            if (label instanceof Class<?> c) {
                classes.add(c);
            }
        }
        return classes;
    }

    private static String binaryName(java.lang.constant.ClassDesc c) {
        return c.packageName().isEmpty() ? c.displayName() : c.packageName() + "." + c.displayName();
    }

    /** Every class a lambda's factory may write the name of: the lookup class's, the implementation's, the types'. */
    private static java.util.List<Class<?>> lambdaClasses(
            java.lang.invoke.MethodHandles.Lookup caller,
            java.lang.invoke.MethodHandle implementation,
            java.util.List<java.lang.invoke.MethodType> types,
            java.util.List<Class<?>> more) {
        java.util.List<Class<?>> out = new java.util.ArrayList<>(more);
        out.add(caller.lookupClass());
        if (implementation != null) {
            try {
                java.lang.invoke.MethodHandleInfo info = caller.revealDirect(implementation);
                out.add(info.getDeclaringClass());
                types.add(info.getMethodType());
            } catch (RuntimeException e) {
                // Not a direct handle: the JDK's factory refuses it itself.
            }
        }
        // The first is the factory's: the constructor of the lambda's class takes what it captures too.
        types.add(types.get(0).changeReturnType(void.class));
        for (java.lang.invoke.MethodType t : types) {
            out.add(t.returnType());
            out.addAll(t.parameterList());
        }
        return out;
    }

    /** {@code MethodType.methodDescriptor}: a type's descriptor, as made the first time anyone asked for it. */
    private static final java.lang.invoke.VarHandle METHOD_DESCRIPTOR = methodDescriptorField();

    private static java.lang.invoke.VarHandle methodDescriptorField() {
        try {
            return trustedLookup().findVarHandle(java.lang.invoke.MethodType.class, "methodDescriptor", String.class);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /**
     * The types' descriptors made afresh when the factory next asks: one made while a copy showed the JDK's name
     * names the JDK's class.
     */
    private static void forgetDescriptors(java.util.List<java.lang.invoke.MethodType> types) {
        if (METHOD_DESCRIPTOR != null) {
            for (java.lang.invoke.MethodType t : types) {
                METHOD_DESCRIPTOR.setVolatile(t, (String) null);
            }
        }
    }

    /**
     * {@code Proxy.newProxyInstance} in the program's code: with the copies among the interfaces and their methods'
     * types showing their surrogate names ({@link Program#asDefined}). {@code Proxy} checks that each is the class its
     * loader finds by its {@code getName}, and writes that name into the proxy's class: a copy's is the JDK's.
     */
    public static Object newProxyInstance(
            ClassLoader loader, Class<?>[] interfaces, java.lang.reflect.InvocationHandler handler) {
        return Program.asDefined(
                interfacesAndTypes(interfaces),
                () -> java.lang.reflect.Proxy.newProxyInstance(loader, interfaces, handler));
    }

    /**
     * {@code MethodHandleProxies.asInterfaceInstance} in the program's code: it makes a proxy of the interface, as
     * {@link #newProxyInstance} does, or its class, by the names of the interface and of its methods' types.
     */
    public static Object asInterfaceInstance(Class<?> iface, java.lang.invoke.MethodHandle target) {
        java.util.List<Class<?>> classes =
                iface == null ? java.util.List.of() : interfacesAndTypes(new Class<?>[] {iface});
        return Program.asDefined(
                classes, () -> java.lang.invoke.MethodHandleProxies.asInterfaceInstance(iface, target));
    }

    private static java.util.List<Class<?>> interfacesAndTypes(Class<?>[] interfaces) {
        java.util.List<Class<?>> classes = new java.util.ArrayList<>();
        for (Class<?> i : interfaces) {
            classes.add(i);
            for (java.lang.reflect.Method m : i.getMethods()) {
                classes.add(m.getReturnType());
                classes.addAll(java.util.List.of(m.getParameterTypes()));
                classes.addAll(java.util.List.of(m.getExceptionTypes()));
            }
        }
        return classes;
    }

    /**
     * {@code Reflection.getCallerClass()} in a copy of a JDK class: the class of whoever called the copy's method
     * (the frame after it), as the JDK's own {@code @CallerSensitive} method would have it.
     */
    public static Class<?> surrogateCallerClass() {
        return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
                .walk(frames -> frames.skip(2)
                        .findFirst()
                        .map(StackWalker.StackFrame::getDeclaringClass)
                        .orElse(null));
    }

    /** {@code MethodHandles.privateLookupIn} in a copy of a JDK class: the access the original had inside java.base. */
    public static java.lang.invoke.MethodHandles.Lookup privateLookupIn(
            Class<?> target, java.lang.invoke.MethodHandles.Lookup caller) throws IllegalAccessException {
        if (TRUSTED == null) {
            return java.lang.invoke.MethodHandles.privateLookupIn(target, caller);
        }
        return TRUSTED.in(target);
    }

    /**
     * What {@code l.getter()} said when {@code l} was serialized by the class as written: without the copies' prefix,
     * and with the method a reference named, from {@code references}, a line for each: the name of the method the
     * rewriter added, then the kind, class, name and descriptor of the reference's own.
     */
    public static String serializedName(java.lang.invoke.SerializedLambda l, String references, String getter) {
        String[] own = reference(l, references);
        String name =
                switch (getter) {
                    case "getImplClass" -> own != null ? own[2] : l.getImplClass();
                    case "getImplMethodName" -> own != null ? own[3] : l.getImplMethodName();
                    case "getImplMethodSignature" -> own != null ? own[4] : l.getImplMethodSignature();
                    case "getCapturingClass" -> l.getCapturingClass();
                    case "getFunctionalInterfaceClass" -> l.getFunctionalInterfaceClass();
                    case "getFunctionalInterfaceMethodName" -> l.getFunctionalInterfaceMethodName();
                    case "getFunctionalInterfaceMethodSignature" -> l.getFunctionalInterfaceMethodSignature();
                    case "getInstantiatedMethodType" -> l.getInstantiatedMethodType();
                    default -> throw new IllegalArgumentException(getter);
                };
        return name.replace(Program.SURROGATE, "");
    }

    /** As {@link #serializedName}, for {@code getImplMethodKind}. */
    public static int serializedKind(java.lang.invoke.SerializedLambda l, String references, String getter) {
        String[] own = reference(l, references);
        return own != null ? Integer.parseInt(own[1]) : l.getImplMethodKind();
    }

    private static String[] reference(java.lang.invoke.SerializedLambda l, String references) {
        String start = l.getImplMethodName() + " ";
        for (String line : references.split("\n")) {
            if (line.startsWith(start)) {
                return line.split(" ");
            }
        }
        return null;
    }

    /**
     * Links a record's {@code hashCode} as {@code ObjectMethods.bootstrap} does (31 times the hash so far, and the next
     * component's), with a component's hash the one {@link SeedsRt#hashCode} gives.
     */
    public static Object recordHashCode(
            java.lang.invoke.MethodHandles.Lookup caller,
            String name,
            java.lang.invoke.TypeDescriptor type,
            Class<?> record,
            String names,
            java.lang.invoke.MethodHandle... getters)
            throws ReflectiveOperationException {
        java.lang.invoke.MethodHandles.Lookup own = java.lang.invoke.MethodHandles.lookup();
        java.lang.invoke.MethodType ofRecord = java.lang.invoke.MethodType.methodType(int.class, record);
        java.lang.invoke.MethodHandle hash = java.lang.invoke.MethodHandles.dropArguments(
                java.lang.invoke.MethodHandles.constant(int.class, 0), 0, record);
        java.lang.invoke.MethodHandle next = own.findStatic(
                LinkageRt.class, "nextHash", java.lang.invoke.MethodType.methodType(int.class, int.class, int.class));
        for (java.lang.invoke.MethodHandle getter : getters) {
            Class<?> c = getter.type().returnType();
            java.lang.invoke.MethodHandle hasher = c.isPrimitive()
                    ? own.findStatic(
                            java.lang.invoke.MethodType.methodType(c).wrap().returnType(),
                            "hashCode",
                            java.lang.invoke.MethodType.methodType(int.class, c))
                    : own.findStatic(
                                    SeedsRt.class,
                                    "objectsHashCode",
                                    java.lang.invoke.MethodType.methodType(int.class, Object.class))
                            .asType(java.lang.invoke.MethodType.methodType(int.class, c));
            hash = java.lang.invoke.MethodHandles.permuteArguments(
                    java.lang.invoke.MethodHandles.filterArguments(
                            next, 0, hash, java.lang.invoke.MethodHandles.filterReturnValue(getter, hasher)),
                    ofRecord,
                    0,
                    0);
        }
        return type instanceof java.lang.invoke.MethodType ? new java.lang.invoke.ConstantCallSite(hash) : hash;
    }

    private static int nextHash(int soFar, int component) {
        return 31 * soFar + component;
    }

    /**
     * Links a record's {@code toString}, {@code equals} or {@code hashCode} to do as {@code ObjectMethods.bootstrap}'s, with a
     * step before a component that threads share is asked ({@link JdkCallsRt#elementsText}): the text a component at a
     * time, so that another thread may come between two; the others before the first.
     */
    public static Object recordMethod(
            java.lang.invoke.MethodHandles.Lookup caller,
            String name,
            java.lang.invoke.TypeDescriptor type,
            int site,
            Class<?> record,
            String names,
            java.lang.invoke.MethodHandle... getters)
            throws Throwable {
        boolean allSeen = true; // None is an object that may be shared: strings, primitives, the record's own arrays.
        for (java.lang.invoke.MethodHandle getter : getters) {
            Class<?> c = getter.type().returnType();
            allSeen &= c.isPrimitive() || c == String.class || c.isArray() || c.isEnum() || c == Class.class;
        }
        Object linked = name.equals("hashCode")
                ? recordHashCode(caller, name, type, record, names, getters)
                : java.lang.runtime.ObjectMethods.bootstrap(caller, name, type, record, names, getters);
        if (allSeen) {
            return linked;
        }
        java.lang.invoke.MethodHandles.Lookup own = java.lang.invoke.MethodHandles.lookup();
        java.lang.invoke.MethodHandle[] components = new java.lang.invoke.MethodHandle[getters.length];
        for (int i = 0; i < getters.length; i++) {
            components[i] = getters[i].asType(java.lang.invoke.MethodType.methodType(Object.class, Object.class));
        }
        java.lang.invoke.MethodHandle method = linked instanceof java.lang.invoke.CallSite s
                ? s.dynamicInvoker()
                : (java.lang.invoke.MethodHandle) linked;
        java.lang.invoke.MethodHandle made;
        if (name.equals("toString")) {
            String[] fields = names.isEmpty() ? new String[0] : names.split(";");
            made = java.lang.invoke.MethodHandles.insertArguments(
                            own.findStatic(
                                    LinkageRt.class,
                                    "recordText",
                                    java.lang.invoke.MethodType.methodType(
                                            String.class,
                                            String.class,
                                            String[].class,
                                            java.lang.invoke.MethodHandle[].class,
                                            int.class,
                                            Object.class)),
                            0,
                            record.getSimpleName(),
                            fields,
                            components,
                            site)
                    .asType(method.type());
        } else {
            boolean equality = name.equals("equals");
            java.lang.invoke.MethodType asked = java.lang.invoke.MethodType.methodType(
                    void.class, Class.class, java.lang.invoke.MethodHandle[].class, int.class, Object.class);
            java.lang.invoke.MethodHandle before = java.lang.invoke.MethodHandles.insertArguments(
                    own.findStatic(
                            LinkageRt.class,
                            equality ? "recordsCompared" : "recordHashed",
                            equality ? asked.appendParameterTypes(Object.class) : asked),
                    0,
                    record,
                    components,
                    site);
            made = java.lang.invoke.MethodHandles.foldArguments(
                    method, before.asType(method.type().changeReturnType(void.class)));
        }
        return type instanceof java.lang.invoke.MethodType ? new java.lang.invoke.ConstantCallSite(made) : made;
    }

    private static String recordText(
            String name, String[] fields, java.lang.invoke.MethodHandle[] components, int site, Object record)
            throws Throwable {
        StringBuilder text = new StringBuilder(name).append('[');
        for (int i = 0; i < fields.length; i++) {
            Object component = (Object) components[i].invokeExact(record);
            JdkCallsRt.elementsText(component, site);
            text.append(i == 0 ? "" : ", ").append(fields[i]).append('=').append(component);
        }
        return text.append(']').toString();
    }

    private static void recordHashed(Class<?> type, java.lang.invoke.MethodHandle[] components, int site, Object record)
            throws Throwable {
        for (java.lang.invoke.MethodHandle component : components) {
            Object c = (Object) component.invokeExact(record);
            if (c != null) {
                JdkCallsRt.readsValue(c, site);
            }
        }
    }

    private static void recordsCompared(
            Class<?> c, java.lang.invoke.MethodHandle[] components, int site, Object record, Object other)
            throws Throwable {
        if (record != other && c.isInstance(other)) {
            recordHashed(c, components, site, record);
            recordHashed(c, components, site, other);
        }
    }
}

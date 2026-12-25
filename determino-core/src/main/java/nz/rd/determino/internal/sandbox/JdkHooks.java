package nz.rd.determino.internal.sandbox;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.MethodInsnNode;

/** The calls of the JDK's that a hook of the run's takes the place of, as the hooks say themselves ({@link InsteadOf}). */
public final class JdkHooks {
    private JdkHooks() {}

    /** The classes whose public static methods may be such hooks. */
    static final List<Class<?>> CLASSES = List.of(
            AtomicsRt.class,
            HandlesRt.class,
            BeansRt.class,
            ClassesRt.class,
            ClocksRt.class,
            FilesRt.class,
            JvmGlobals.class,
            MemoryRt.class,
            MonitorsRt.class,
            ParkingRt.class,
            ProcessRt.class,
            SeedsRt.class,
            SocketsRt.class,
            SystemRt.class,
            ThreadsRt.class,
            TimeRt.class);

    /** One hook, for one of the JDK's methods: the call of it, and {@code byName} it as reflection calls it, without a site. */
    record Hook(InsteadOf.Code in, boolean site, boolean ofSuper, MethodInsnNode call, Method byName) {}

    /** The hooks by the method each is for. */
    private static final Map<String, Hook> TABLE = new HashMap<>();

    /** By what follows the class in a method's key, the classes whose subclasses' calls are meant too. */
    private static final Map<String, List<String>> INHERITED = new HashMap<>();

    static {
        for (Class<?> c : CLASSES) {
            for (Method m : c.getMethods()) {
                InsteadOf of = m.getAnnotation(InsteadOf.class);
                if (of == null) {
                    continue;
                }
                String desc = Type.getMethodDescriptor(m);
                Hook hook = new Hook(
                        of.in(),
                        of.site(),
                        of.ofSuper(),
                        new MethodInsnNode(Opcodes.INVOKESTATIC, Type.getInternalName(c), m.getName(), desc, false),
                        of.site() ? withoutSite(m) : m);
                for (String method : of.value()) {
                    String key = key(method, m, of);
                    if (TABLE.put(key, hook) != null) {
                        throw new IllegalStateException("two hooks for " + key);
                    }
                    if (of.subclasses()) {
                        String owner = method.substring(0, classEnd(method)).replace('.', '/');
                        INHERITED
                                .computeIfAbsent(key.substring(owner.length()), k -> new ArrayList<>())
                                .add(owner);
                    }
                }
            }
        }
    }

    /** For {@code Object}'s and {@code Enum}'s {@code hashCode()}: a call of one that code names is rewritten elsewhere. */
    private static final Method HASH_CODE, ENUMS_HASH_CODE;

    static {
        try {
            HASH_CODE = SeedsRt.class.getMethod("hashCode", Object.class);
            ENUMS_HASH_CODE = SeedsRt.class.getMethod("enumsHashCode", Enum.class);
        } catch (NoSuchMethodException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** The overload of {@code hook} that takes no site; null if it has none. */
    private static Method withoutSite(Method hook) {
        Class<?>[] types = hook.getParameterTypes();
        try {
            return hook.getDeclaringClass().getMethod(hook.getName(), java.util.Arrays.copyOf(types, types.length - 1));
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    private static int classEnd(String method) {
        int hash = method.indexOf('#');
        return hash >= 0 ? hash : method.lastIndexOf('.');
    }

    /**
     * {@code method}, as {@link InsteadOf} names it, in the table: its class, how it is called ({@code .} a static method,
     * {@code #} through a reference, {@code ^} by {@code super}), its name and its descriptor.
     */
    private static String key(String method, Method hook, InsteadOf of) {
        boolean instance = method.indexOf('#') >= 0;
        int end = classEnd(method);
        Type[] args = Type.getArgumentTypes(hook);
        List<Type> own = List.of(args)
                .subList(instance ? 1 : 0, args.length - (of.site() ? 1 : 0) - (of.ofSuper() ? 1 : 0));
        return method.substring(0, end).replace('.', '/')
                + (of.ofSuper() ? '^' : instance ? '#' : '.')
                + method.substring(end + 1)
                + Type.getMethodDescriptor(Type.getReturnType(hook), own.toArray(Type[]::new));
    }

    /** What {@code call} calls, as a key of the table has it after the class. */
    private static String member(MethodInsnNode call) {
        char how =
                switch (call.getOpcode()) {
                    case Opcodes.INVOKESTATIC -> '.';
                    case Opcodes.INVOKESPECIAL -> '^';
                    default -> '#';
                };
        return how + call.name + call.desc;
    }

    /** Whether {@code call}'s own class and method have a hook for all code, the copies' too. */
    static boolean everywhere(MethodInsnNode call) {
        Hook hook = TABLE.get(call.owner + member(call));
        return hook != null && hook.in == InsteadOf.Code.ALL;
    }

    /** The hook in the place of {@code call}; null if it has none. */
    static Hook of(MethodInsnNode call, RewriteContext ctx) {
        if (call.name.equals("<init>")) {
            return null;
        }
        String member = member(call);
        Hook hook = TABLE.get(call.owner + member);
        if (hook == null) {
            for (String declares : INHERITED.getOrDefault(member, List.of())) {
                if (declares.equals("java/lang/Object") || ctx.facts.isA(call.owner, declares)) {
                    hook = TABLE.get(declares + member);
                    break;
                }
            }
        }
        if (hook == null) {
            return null;
        }
        boolean here =
                switch (hook.in) {
                    case PROGRAM -> ctx.asProgram() || ctx.isLogging();
                    case NOT_COPIES -> !ctx.isSurrogate();
                    case ALL -> true;
                };
        return here ? hook : null;
    }

    /**
     * The hook in the place of the JDK's {@code method} where {@code from}'s code calls it by reflection or a handle: a
     * static method, which takes an instance method's receiver first. Null if it has none.
     */
    static Method of(Method method, Class<?> from) {
        if (method.getName().equals("hashCode") && method.getParameterCount() == 0 && !Program.isCopy(from)) {
            if (method.getDeclaringClass() == Object.class) {
                return HASH_CODE;
            } else if (method.getDeclaringClass() == Enum.class) {
                return ENUMS_HASH_CODE;
            }
        }
        char how = java.lang.reflect.Modifier.isStatic(method.getModifiers()) ? '.' : '#';
        Hook hook = TABLE.get(Type.getInternalName(method.getDeclaringClass()) + how + method.getName()
                + Type.getMethodDescriptor(method));
        return hook == null || hook.in != InsteadOf.Code.ALL && Program.isCopy(from)
                ? null
                : hook.byName;
    }

    /** Whether {@code m} is a hook of the table, not a method that has one. */
    static boolean isHook(Method m) {
        return CLASSES.contains(m.getDeclaringClass());
    }

    /** The JDK's classes (internal names) that have a method with a hook. */
    public static Set<String> classes() {
        Set<String> out = new java.util.HashSet<>();
        TABLE.keySet().forEach(key -> out.add(key.split("[.#^]", 2)[0]));
        return out;
    }

    /** Every key of the table: for tests. */
    static Set<String> keys() {
        return TABLE.keySet();
    }
}

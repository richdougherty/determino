package nz.rd.determino.internal.sandbox;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;

/**
 * Where the run's code meets the JDK's code outside with a value of a group the run copies and doesn't step inside
 * (java.util's collections and what makes and passes them, {@code JdkScopes.JAVA_UTIL_SURROGATES}): a call or field access
 * of a class outside whose descriptor names one. Each class inside is named by the copies' names once it is read, so
 * such a call names a method the class outside doesn't have. It is made instead under the JDK's own descriptor, each value
 * of the group crossing as {@link SeamsRt} converts it: arguments out, the result in. Done first, before any other
 * rewriting, so that the rest of the rewriter and its hooks see the JDK's descriptors as they were.
 */
final class Seams {
    private static final String RT = Type.getInternalName(SeamsRt.class);
    private static final String TO_HOST = "(Ljava/lang/Object;Ljava/lang/Class;)Ljava/lang/Object;";
    private static final Pattern COPY = Pattern.compile("L" + Pattern.quote(Program.SURROGATE) + "([^;]+);");
    private static final Pattern HOST = Pattern.compile("L([^;]+);");

    private final Program program;
    private final ClassFacts facts;

    Seams(Program program, ClassFacts facts) {
        this.program = program;
        this.facts = facts;
    }

    /**
     * Whether a JDK class's copy (by the JDK class's internal name) crosses the seam: one not stepped inside, whose
     * code is the JDK's, run as written, and whose values the JDK's code outside takes as the host's. An enum's constant
     * crosses even so, as the constant of its name ({@code FileTime.to(TimeUnit)}): nothing of the run is in it.
     */
    private boolean crosses(String jdkClass) {
        return !program.view(Program.SURROGATE + jdkClass).steppedInside() || isEnum(jdkClass);
    }

    private boolean isEnum(String jdkClass) {
        return enums.computeIfAbsent(jdkClass, n -> {
            try {
                return Class.forName(n.replace('/', '.'), false, ClassLoader.getPlatformClassLoader())
                        .isEnum();
            } catch (ClassNotFoundException | LinkageError e) {
                return false;
            }
        });
    }

    private final Map<String, Boolean> enums = new HashMap<>();

    /** Every seam in {@code cn}'s methods, crossed, and its overrides of methods outside bridged. */
    void cross(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            cross(cn, m);
        }
        overrides(cn);
    }

    /** Whether a class is the program's, whether or not it is stepped inside, or a copy that is stepped inside. */
    private boolean crossesAsProgram(ClassNode cn) {
        return !cn.name.startsWith(Program.SURROGATE) || program.view(cn.name).steppedInside();
    }

    /**
     * A program's class (or a copy written as one) that overrides a method of a class or interface outside ({@code
     * ClassLoader.findResources}) has the method under the copies' descriptor, which the JDK's code doesn't call: a
     * bridge under the JDK's descriptor calls it, each value crossing. The class or interface outside may be above a
     * class or interface of the program's, and the method one the class inherits: then the bridge is in the first class
     * down that has both.
     */
    private void overrides(ClassNode cn) {
        if ((cn.access & Opcodes.ACC_INTERFACE) != 0 || !crossesAsProgram(cn)) {
            return;
        }
        Set<String> above = new LinkedHashSet<>();
        outsideAbove(cn.superName, above);
        Set<String> all = new LinkedHashSet<>();
        cn.interfaces.forEach(i -> outsideAbove(i, all));
        all.addAll(above);
        Set<String> declared = new HashSet<>();
        for (MethodNode m : cn.methods) {
            declared.add(m.name + m.desc);
        }
        for (String type : all) {
            for (Crossing c : crossings.computeIfAbsent(type, this::crossings)) {
                String run = c.name + c.run;
                boolean here = declared.contains(run)
                        || inherits(cn.superName, cn.interfaces, run)
                                && !(above.contains(type) && inherits(cn.superName, List.of(), run));
                if (here && declared.add(c.name + c.host)) {
                    cn.methods.add(bridge(cn.name, c.name, c.run, c.host));
                }
            }
        }
    }

    /** Adds {@code type} (internal name; or null), if outside, or else the nearest classes and interfaces outside above it. */
    private void outsideAbove(String type, Set<String> found) {
        if (type == null) {
            return;
        }
        if (outside(type)) {
            found.add(type);
        } else if (program.view(type).steppedInside()) {
            facts.interfaces(type).forEach(i -> outsideAbove(i, found)); // Reads its superclass too.
            outsideAbove(facts.superName(type), found);
        }
    }

    /** Whether a class with this superclass and these interfaces has {@code method} (name and descriptor) from one inside. */
    private boolean inherits(String superName, List<String> interfaces, String method) {
        return facts.declaresOrInherits(superName, method)
                || interfaces.stream().anyMatch(i -> facts.declaresOrInherits(i, method));
    }

    /** A method of a class outside, under the JDK's descriptor and the copies'. */
    private record Crossing(String name, String run, String host) {}

    private final Map<String, List<Crossing>> crossings = new HashMap<>();

    /** The methods of a class outside that a subclass may override and whose descriptor names a copy that crosses. */
    private List<Crossing> crossings(String type) {
        List<Crossing> out = new ArrayList<>();
        for (Method h : overridable(type)) {
            String host = Type.getMethodDescriptor(h);
            String run = runDesc(host);
            if (run != null) {
                out.add(new Crossing(h.getName(), run, host));
            }
        }
        return out;
    }

    /** The methods of a class outside that a subclass may override. */
    private static List<Method> overridable(String type) {
        Class<?> c;
        try {
            c = Class.forName(type.replace('/', '.'), false, ClassLoader.getPlatformClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            return List.of();
        }
        List<Method> out = new ArrayList<>(List.of(c.getMethods()));
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            for (Method m : k.getDeclaredMethods()) {
                if (Modifier.isProtected(m.getModifiers())) {
                    out.add(m);
                }
            }
        }
        out.removeIf(m -> (m.getModifiers() & (Modifier.STATIC | Modifier.FINAL | Modifier.PRIVATE)) != 0);
        // Reflection's order isn't specified, and HotSpot's differs between JDK builds (Linux's and Windows' put
        // ThreadLocalRandom's ints, longs and doubles in other orders): the bridges are added in this order, so it is
        // made the same everywhere.
        out.sort(java.util.Comparator.comparing((Method m) -> m.getName() + Type.getMethodDescriptor(m))
                .thenComparing(m -> m.getDeclaringClass().getName()));
        return out;
    }

    /** {@code host}, a JDK descriptor, as the copies name it; null if it names no copy that crosses, or one in an array. */
    private String runDesc(String host) {
        StringBuilder sb = new StringBuilder();
        boolean any = false;
        Matcher t = HOST.matcher(host);
        while (t.find()) {
            // An enum that this run makes no copy of keeps its name, whatever else the method takes.
            boolean crosses = crosses(t.group(1)) && program.hasSurrogate(t.group(1));
            if (crosses && t.start() > 0 && host.charAt(t.start() - 1) == '[') {
                return null;
            }
            any |= crosses;
            t.appendReplacement(
                    sb, Matcher.quoteReplacement(crosses ? "L" + Program.SURROGATE + t.group(1) + ";" : t.group()));
        }
        return any ? t.appendTail(sb).toString() : null;
    }

    /** A method under the JDK's descriptor that calls the class's own under the copies', each value crossing. */
    private static MethodNode bridge(String owner, String name, String run, String host) {
        MethodNode b = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_SYNTHETIC, name, host, null, null);
        Type[] runArgs = Type.getArgumentTypes(run);
        Type[] hostArgs = Type.getArgumentTypes(host);
        b.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        int slot = 1;
        for (int i = 0; i < hostArgs.length; i++) {
            b.instructions.add(new VarInsnNode(hostArgs[i].getOpcode(Opcodes.ILOAD), slot));
            slot += hostArgs[i].getSize();
            if (!runArgs[i].equals(hostArgs[i])) {
                b.instructions.add(toRun(runArgs[i]));
            }
        }
        b.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, owner, name, run, false));
        Type ret = Type.getReturnType(host);
        if (!ret.equals(Type.getReturnType(run))) {
            b.instructions.add(toHost(ret));
        }
        b.instructions.add(new InsnNode(ret.getOpcode(Opcodes.IRETURN)));
        b.maxLocals = slot;
        b.maxStack = slot + 2;
        return b;
    }

    /**
     * Every seam in {@code m}, a method of {@code cn}, crossed. A result the JDK's code outside gives as an object
     * (a {@code StackWalker.walk}'s, an {@code AtomicReference}'s) crosses too, if it is the JDK's value of a class
     * the run copies; not in a copy not stepped inside, whose code is the JDK's own.
     */
    void cross(ClassNode cn, MethodNode m) {
        int size = m.instructions.size();
        implementers(cn, m);
        boolean erased = crossesAsProgram(cn);
        for (AbstractInsnNode insn : m.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call && hostCall(call) instanceof String host) {
                call(m, call, host);
            }
            if (insn instanceof MethodInsnNode call && outside(call.owner) && !polymorphic(call.owner)) {
                if (erased) {
                    reflective(cn, m, call);
                }
                if (call.name.equals("equals") && call.desc.equals("(Ljava/lang/Object;)Z") && jdksMap(call.owner)) {
                    // properties.equals(aMapOfTheRuns): the host's code asks whether it is a Map, the host's.
                    m.instructions.insertBefore(call, rt("toHostErased", "(Ljava/lang/Object;)Ljava/lang/Object;"));
                }
                if (erased
                        && call.desc.endsWith(")Ljava/lang/Object;")
                        && !call.owner.startsWith("jdk/internal/")
                        && !call.owner.startsWith("sun/")) {
                    InsnList code = new InsnList();
                    code.add(new LdcInsnNode(Type.getObjectType(cn.name)));
                    code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RT, "toRunErased", TO_HOST, false));
                    m.instructions.insert(call, code);
                }
            } else if (insn instanceof FieldInsnNode f && outside(f.owner)) {
                String host = hostDesc(f.desc);
                if (host != null) {
                    field(m, f, host);
                }
            }
        }
        if (m.instructions.size() != size) {
            m.maxStack += 2; // A crossing pushes its type: room for the passes after this one to analyse the code.
        }
    }

    /** Whether a class outside (internal name) is a {@code Map}: {@code Properties}, and what extends it. */
    private static boolean jdksMap(String type) {
        try {
            return Map.class.isAssignableFrom(
                    Class.forName(type.replace('/', '.'), false, ClassLoader.getPlatformClassLoader()));
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    private static final String LOOKUP = "java/lang/invoke/MethodHandles$Lookup";
    private static final String HANDLE = "Ljava/lang/invoke/MethodHandle;";
    private static final String EXECUTABLE = "Ljava/lang/reflect/Executable;";

    /**
     * The program's reflection on the JDK's code outside, where no descriptor names the values that cross:
     * {@code Method.invoke}'s and {@code Constructor.newInstance}'s receiver and arguments cross by the method's own
     * types ({@link SeamsRt#invokeArguments}); a {@code Lookup} finds a method outside by the host's types
     * ({@link SeamsRt#hostType}), and the handle it gives takes and gives the run's ({@link SeamsRt#runHandle}).
     */
    private static void reflective(ClassNode cn, MethodNode m, MethodInsnNode call) {
        InsnList before = new InsnList();
        boolean handle = false;
        switch (call.owner + "." + call.name + call.desc) {
            case "java/lang/reflect/Method.invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;" -> {
                int args = m.maxLocals++, receiver = m.maxLocals++, method = m.maxLocals++;
                before.add(new VarInsnNode(Opcodes.ASTORE, args));
                before.add(new VarInsnNode(Opcodes.ASTORE, receiver));
                before.add(new LdcInsnNode(Type.getObjectType(cn.name)));
                before.add(rt("invoked", "(Ljava/lang/reflect/Method;Ljava/lang/Class;)Ljava/lang/reflect/Method;"));
                before.add(new VarInsnNode(Opcodes.ASTORE, method));
                before.add(new VarInsnNode(Opcodes.ALOAD, method));
                before.add(new VarInsnNode(Opcodes.ALOAD, method));
                before.add(new VarInsnNode(Opcodes.ALOAD, receiver));
                before.add(rt("invokeReceiver", "(" + EXECUTABLE + "Ljava/lang/Object;)Ljava/lang/Object;"));
                before.add(new VarInsnNode(Opcodes.ALOAD, method));
                before.add(new VarInsnNode(Opcodes.ALOAD, receiver));
                before.add(new VarInsnNode(Opcodes.ALOAD, args));
                before.add(rt(
                        "invokeArguments",
                        "(" + EXECUTABLE + "Ljava/lang/Object;[Ljava/lang/Object;)[Ljava/lang/Object;"));
                before.add(new VarInsnNode(Opcodes.ASTORE, args));
                before.add(new VarInsnNode(Opcodes.ASTORE, receiver));
                before.add(new InsnNode(Opcodes.POP));
                given(before, cn, method, receiver, args);
                before.add(rt(
                        "invokedNow",
                        "(Ljava/lang/reflect/Method;Ljava/lang/Object;[Ljava/lang/Object;Ljava/lang/Class;)Ljava/lang/reflect/Method;"));
                before.add(new VarInsnNode(Opcodes.ALOAD, receiver));
                given(before, cn, method, receiver, args);
                before.add(rt(
                        "givenNow",
                        "(Ljava/lang/reflect/Method;Ljava/lang/Object;[Ljava/lang/Object;Ljava/lang/Class;)[Ljava/lang/Object;"));
            }
            case "java/lang/reflect/Constructor.newInstance([Ljava/lang/Object;)Ljava/lang/Object;" -> {
                int args = m.maxLocals++;
                before.add(new VarInsnNode(Opcodes.ASTORE, args));
                before.add(new InsnNode(Opcodes.DUP));
                before.add(new VarInsnNode(Opcodes.ALOAD, args));
                before.add(rt("invokeArguments", "(" + EXECUTABLE + "[Ljava/lang/Object;)[Ljava/lang/Object;"));
            }
            case LOOKUP + ".findVirtual(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)" + HANDLE,
                    LOOKUP + ".findStatic(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)"
                            + HANDLE -> {
                int type = m.maxLocals++, name = m.maxLocals++;
                before.add(new VarInsnNode(Opcodes.ASTORE, type));
                before.add(new VarInsnNode(Opcodes.ASTORE, name));
                before.add(new InsnNode(Opcodes.DUP));
                before.add(new VarInsnNode(Opcodes.ALOAD, type));
                before.add(rt("hostType", HOST_TYPE));
                before.add(new VarInsnNode(Opcodes.ALOAD, name));
                before.add(new InsnNode(Opcodes.SWAP));
                handle = true;
            }
            case LOOKUP + ".findConstructor(Ljava/lang/Class;Ljava/lang/invoke/MethodType;)" + HANDLE -> {
                int type = m.maxLocals++;
                before.add(new VarInsnNode(Opcodes.ASTORE, type));
                before.add(new InsnNode(Opcodes.DUP));
                before.add(new VarInsnNode(Opcodes.ALOAD, type));
                before.add(rt("hostType", HOST_TYPE));
                handle = true;
            }
            case LOOKUP + ".unreflect(Ljava/lang/reflect/Method;)" + HANDLE,
                    LOOKUP + ".unreflectConstructor(Ljava/lang/reflect/Constructor;)" + HANDLE -> handle = true;
            default -> {
                return;
            }
        }
        m.instructions.insertBefore(call, before);
        if (handle) {
            InsnList after = new InsnList();
            after.add(new LdcInsnNode(Type.getObjectType(cn.name)));
            after.add(rt("runHandle", "(" + HANDLE + "Ljava/lang/Class;)" + HANDLE));
            m.instructions.insert(call, after);
        }
    }

    private static void given(InsnList code, ClassNode cn, int method, int receiver, int args) {
        code.add(new VarInsnNode(Opcodes.ALOAD, method));
        code.add(new VarInsnNode(Opcodes.ALOAD, receiver));
        code.add(new VarInsnNode(Opcodes.ALOAD, args));
        code.add(new LdcInsnNode(Type.getObjectType(cn.name)));
    }

    private static final String HOST_TYPE =
            "(Ljava/lang/Class;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodType;";

    private static MethodInsnNode rt(String name, String desc) {
        return new MethodInsnNode(Opcodes.INVOKESTATIC, RT, name, desc, false);
    }

    /** A method handle's or VarHandle's invoke, whose descriptor is the call's own: the copies' types are its types. */
    private static boolean polymorphic(String owner) {
        return owner.equals("java/lang/invoke/MethodHandle") || owner.equals("java/lang/invoke/VarHandle");
    }

    /**
     * The JDK's descriptor for a call that crosses: one whose descriptor names a copy that crosses, of a method of a
     * class outside, or of one a program's class inherits from one ({@code System.Logger.log(Level, Supplier)}).
     * Null for any other call.
     */
    private String hostCall(MethodInsnNode call) {
        if (polymorphic(call.owner)) {
            return null;
        }
        String host = hostDesc(call.desc);
        return host != null && (outside(call.owner) || facts.inheritedFromOutside(call.owner, call.name + call.desc))
                ? host
                : null;
    }

    /** Whether a class (internal name) is the JDK's or the sandbox's own, outside the run: not the program's, nor a copy. */
    private static boolean outside(String owner) {
        return !owner.startsWith("[") && !SiteRewriter.isGuest(owner);
    }

    /**
     * {@code desc} with each copy that crosses (one not stepped inside) under the JDK's name again; null if it names none, or
     * names one in an array (which doesn't cross).
     */
    String hostDesc(String desc) {
        Matcher t = COPY.matcher(desc);
        StringBuilder sb = new StringBuilder();
        boolean any = false;
        while (t.find()) {
            boolean crosses = crosses(t.group(1));
            if (crosses && (t.start() > 0 && desc.charAt(t.start() - 1) == '[' || !isPublic(t.group(1)))) {
                return null;
            }
            any |= crosses;
            t.appendReplacement(sb, Matcher.quoteReplacement(crosses ? "L" + t.group(1) + ";" : t.group()));
        }
        return any ? t.appendTail(sb).toString() : null;
    }

    /** Whether a JDK class is public: one that isn't is no API of the JDK's, only its own code's. */
    private boolean isPublic(String jdkClass) {
        return publicClasses.computeIfAbsent(jdkClass, n -> {
            try {
                return Modifier.isPublic(Class.forName(n.replace('/', '.'), false, ClassLoader.getPlatformClassLoader())
                        .getModifiers());
            } catch (ClassNotFoundException | LinkageError e) {
                return false;
            }
        });
    }

    private final Map<String, Boolean> publicClasses = new HashMap<>();

    private void call(MethodNode m, MethodInsnNode call, String host) {
        Type[] runArgs = Type.getArgumentTypes(call.desc);
        Type[] hostArgs = Type.getArgumentTypes(host);
        InsnList[] crossing = new InsnList[runArgs.length];
        for (int i = 0; i < runArgs.length; i++) {
            crossing[i] = runArgs[i].equals(hostArgs[i]) ? null : toHost(hostArgs[i]);
        }
        convert(m, call, runArgs, crossing);
        Type runRet = Type.getReturnType(call.desc);
        Type hostRet = Type.getReturnType(host);
        call.desc = host;
        if (!runRet.equals(hostRet)) {
            m.instructions.insert(call, toRun(runRet));
        }
    }

    /**
     * Each operand of {@code at} ({@code operands}, the deepest first) that has code in {@code conversions} converted
     * by it, just before {@code at}: the operands above the deepest such one kept in new locals meanwhile.
     */
    private static void convert(MethodNode m, AbstractInsnNode at, Type[] operands, InsnList[] conversions) {
        int first = 0;
        while (first < operands.length && conversions[first] == null) {
            first++;
        }
        if (first == operands.length) {
            return;
        }
        InsnList code = new InsnList();
        Operands held = Operands.take(m, operands, first + 1, code);
        code.add(conversions[first]);
        for (int i = first + 1; i < operands.length; i++) {
            code.add(held.load(i));
            if (conversions[i] != null) {
                code.add(conversions[i]);
            }
        }
        m.instructions.insertBefore(at, code);
    }

    private void field(MethodNode m, FieldInsnNode f, String host) {
        Type run = Type.getType(f.desc);
        f.desc = host;
        if (f.getOpcode() == Opcodes.GETFIELD || f.getOpcode() == Opcodes.GETSTATIC) {
            m.instructions.insert(f, toRun(run));
        } else {
            m.instructions.insertBefore(f, toHost(Type.getType(host)));
        }
    }

    // The JDK's classes outside that are one of the group's interfaces to the JDK.

    /**
     * A value of a class outside the group that implements one of the group's interfaces (a {@code Path} is an
     * {@code Iterable}, a {@code Collator} a {@code Comparator}, {@code Properties} a {@code Map} through {@code
     * Hashtable}) is the host's interface, not the run's: where the run's code passes it on as the run's (an
     * argument, a receiver, a field, a return value, an array element), it crosses as a proxy of the run's
     * interfaces ({@link SeamsRt#toRun}). A frame analysis finds those places by the value's declared type. Where
     * the type is lost (an {@code Object}, as a collection's element), a cast or {@code instanceof} of the run's
     * interface asks {@link SeamsRt#cast} and {@link SeamsRt#isInstance}, which take the host's value as the run's;
     * and one of the class outside takes a proxy of it as the value it stands for.
     */
    private void implementers(ClassNode cn, MethodNode m) {
        for (AbstractInsnNode insn : m.instructions.toArray()) {
            if (insn instanceof TypeInsnNode t
                    && (t.getOpcode() == Opcodes.CHECKCAST || t.getOpcode() == Opcodes.INSTANCEOF)
                    && (runInterface(t.desc) || implementer(t.desc))) {
                InsnList code = new InsnList();
                code.add(new LdcInsnNode(Type.getObjectType(t.desc)));
                if (t.getOpcode() == Opcodes.CHECKCAST) {
                    code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RT, "cast", TO_HOST, false));
                    m.instructions.insertBefore(t, code);
                } else {
                    code.add(new MethodInsnNode(
                            Opcodes.INVOKESTATIC, RT, "isInstance", "(Ljava/lang/Object;Ljava/lang/Class;)Z", false));
                    m.instructions.insert(t, code);
                    m.instructions.remove(t);
                }
            }
        }
        if (!mentionsImplementer(m)) {
            return;
        }
        m.maxStack += 2;
        Frame<BasicValue>[] frames;
        try {
            frames = new Analyzer<>(new Declared()).analyze(cn.name, m);
        } catch (AnalyzerException | RuntimeException e) {
            return;
        }
        AbstractInsnNode[] insns = m.instructions.toArray();
        for (int i = 0; i < insns.length; i++) {
            Frame<BasicValue> f = frames[i];
            if (f == null) {
                continue;
            }
            AbstractInsnNode insn = insns[i];
            Type[] operands = operands(m, insn, f);
            if (operands == null) {
                continue;
            }
            InsnList[] crossing = new InsnList[operands.length];
            boolean any = false;
            for (int k = 0; k < operands.length; k++) {
                BasicValue v = f.getStack(f.getStackSize() - operands.length + k);
                if (operands[k].getSort() == Type.OBJECT
                        && runInterface(operands[k].getInternalName())
                        && v.getType() != null
                        && implementer(v.getType())) {
                    crossing[k] = toRun(operands[k]);
                    any = true;
                }
            }
            if (any) {
                convert(m, insn, operands, crossing);
            }
        }
        joins(cn, m, insns, frames);
    }

    /**
     * Where paths meet and the class file's frame says {@code Hashtable} (or {@code Dictionary}) of a value that may be
     * {@code Properties} ({@code c ? properties : new Hashtable<>()}, a local set in a {@code try} whose handler reads it),
     * the frame says {@code Object}, which it is either way: it is converted where it is used, as one is that no paths
     * meet for. (An interface needs none of this: the verifier takes any class for one.)
     */
    private void joins(ClassNode cn, MethodNode m, AbstractInsnNode[] insns, Frame<BasicValue>[] frames) {
        Map<FrameNode, List<Object>> all = ThisSlot.locals(cn, m);
        boolean any = false;
        for (int i = 0; i < insns.length; i++) {
            Frame<BasicValue> at = frames[i];
            if (!(insns[i] instanceof FrameNode frame) || at == null) {
                continue;
            }
            List<Object> locals = all.get(frame);
            int slot = 0;
            for (int k = 0; k < locals.size(); k++) {
                Object type = locals.get(k);
                if (isTable(type) && comesAsImplementer(at.getLocal(slot))) {
                    locals.set(k, "java/lang/Object");
                    any = true;
                }
                slot += type == Opcodes.LONG || type == Opcodes.DOUBLE ? 2 : 1;
            }
            for (int k = 0; frame.stack != null && k < frame.stack.size(); k++) {
                if (isTable(frame.stack.get(k)) && comesAsImplementer(at.getStack(k))) {
                    frame.stack = new ArrayList<>(frame.stack);
                    frame.stack.set(k, "java/lang/Object");
                }
            }
        }
        if (any) {
            all.forEach(ThisSlot::inFull); // Each may have been what changed since the one before.
        }
    }

    private boolean comesAsImplementer(BasicValue v) {
        return v.getType() != null && implementer(v.getType());
    }

    private boolean isTable(Object frameType) {
        return (HASHTABLE.equals(frameType) || DICTIONARY.equals(frameType)) && runInterface((String) frameType);
    }

    /**
     * The types of the operands {@code insn} takes that may be passed on as the run's interface (the deepest first):
     * a call's (its receiver's only where one of the group's methods is called on it), a field write's, a return's and an
     * array store's; null for any other instruction, and for a call or field outside that crosses already.
     */
    private Type[] operands(MethodNode m, AbstractInsnNode insn, Frame<BasicValue> f) {
        Type object = Type.getObjectType("java/lang/Object");
        if (insn instanceof MethodInsnNode call) {
            if (hostCall(call) != null) {
                return null;
            }
            Type[] args = Type.getArgumentTypes(call.desc);
            if (call.getOpcode() == Opcodes.INVOKESTATIC) {
                return args;
            }
            Type[] all = new Type[args.length + 1];
            all[0] = call.getOpcode() == Opcodes.INVOKEINTERFACE
                            || call.getOpcode() == Opcodes.INVOKEVIRTUAL && runInterface(call.owner)
                    ? Type.getObjectType(call.owner)
                    : object;
            System.arraycopy(args, 0, all, 1, args.length);
            return all;
        } else if (insn instanceof InvokeDynamicInsnNode indy) {
            return Type.getArgumentTypes(indy.desc);
        } else if (insn instanceof FieldInsnNode put
                && (put.getOpcode() == Opcodes.PUTFIELD || put.getOpcode() == Opcodes.PUTSTATIC)) {
            if (outside(put.owner) && hostDesc(put.desc) != null) {
                return null;
            }
            Type value = Type.getType(put.desc);
            return put.getOpcode() == Opcodes.PUTSTATIC ? new Type[] {value} : new Type[] {object, value};
        } else if (insn.getOpcode() == Opcodes.ARETURN) {
            return new Type[] {Type.getReturnType(m.desc)};
        } else if (insn.getOpcode() == Opcodes.AASTORE) {
            Type array = f.getStack(f.getStackSize() - 3).getType();
            Type element = array != null && array.getSort() == Type.ARRAY
                    ? Type.getType(array.getDescriptor().substring(1))
                    : object;
            return new Type[] {object, Type.INT_TYPE, element};
        }
        return null;
    }

    /** Whether {@code m} has a value of a class outside that implements the group's interfaces: a quick look first. */
    private boolean mentionsImplementer(MethodNode m) {
        for (Type t : Type.getArgumentTypes(m.desc)) {
            if (implementer(t)) {
                return true;
            }
        }
        for (AbstractInsnNode insn : m.instructions) {
            Type t = null;
            if (insn instanceof MethodInsnNode call) {
                t = Type.getReturnType(call.desc);
            } else if (insn instanceof InvokeDynamicInsnNode indy) {
                t = Type.getReturnType(indy.desc);
            } else if (insn instanceof FieldInsnNode get
                    && (get.getOpcode() == Opcodes.GETFIELD || get.getOpcode() == Opcodes.GETSTATIC)) {
                t = Type.getType(get.desc);
            } else if (insn instanceof TypeInsnNode made && made.getOpcode() != Opcodes.INSTANCEOF) {
                t = Type.getObjectType(made.desc);
            }
            if (t != null && implementer(t.getSort() == Type.ARRAY ? t.getElementType() : t)) {
                return true;
            }
        }
        return false;
    }

    /** A value's type as declared; where two paths disagree, {@link #MAYBE} if either may be an implementer's. */
    private final class Declared extends BasicInterpreter {
        Declared() {
            super(Opcodes.ASM9);
        }

        @Override
        public BasicValue newValue(Type type) {
            if (type != null && (type.getSort() == Type.OBJECT || type.getSort() == Type.ARRAY)) {
                return new BasicValue(type);
            }
            return super.newValue(type);
        }

        @Override
        public BasicValue binaryOperation(AbstractInsnNode insn, BasicValue array, BasicValue index)
                throws AnalyzerException {
            if (insn.getOpcode() == Opcodes.AALOAD
                    && array.getType() != null
                    && array.getType().getSort() == Type.ARRAY) {
                return newValue(Type.getType(array.getType().getDescriptor().substring(1)));
            }
            return super.binaryOperation(insn, array, index);
        }

        @Override
        public BasicValue merge(BasicValue a, BasicValue b) {
            if (!a.equals(b) && a.isReference() && b.isReference()) {
                if (NULL.equals(a.getType()) || NULL.equals(b.getType())) {
                    return NULL.equals(a.getType()) ? b : a; // A local set to null at first, then to its value.
                }
                return implementer(a.getType()) || implementer(b.getType()) ? MAYBE : BasicValue.REFERENCE_VALUE;
            }
            return super.merge(a, b);
        }
    }

    /** What the analysis says of {@code null}. */
    private static final Type NULL = Type.getObjectType("null");

    /** A value that is one of several types, one of them an implementer's. */
    private static final BasicValue MAYBE = new BasicValue(Type.getObjectType("determino/seams/MaybeImplementer"));

    private boolean implementer(Type t) {
        return t.getSort() == Type.OBJECT && implementer(t.getInternalName());
    }

    /**
     * Whether a class or interface (internal name) is outside the group but one of the group's interfaces to the JDK
     * ({@code java/nio/file/Path}, {@code java/text/Collator}, {@code java/util/Properties}), or is the program's and
     * extends or implements one.
     */
    private boolean implementer(String type) {
        if (type.equals(MAYBE.getType().getInternalName())) {
            return true;
        }
        if (type.startsWith(Program.SURROGATE) || type.startsWith("[")) {
            return false;
        }
        Boolean known = implementers.get(type);
        if (known != null) {
            return known;
        }
        boolean is = false;
        if (SiteRewriter.isGuest(type)) {
            implementers.put(type, false); // A cycle is a broken class file: nothing to find through it.
            for (String i : facts.interfaces(type)) { // Reads its superclass too.
                is |= implementer(i);
            }
            String s = facts.superName(type);
            is |= s != null && implementer(s);
        } else {
            is = jdkImplementer(type);
        }
        implementers.put(type, is);
        return is;
    }

    private final Map<String, Boolean> implementers = new HashMap<>();

    private boolean jdkImplementer(String type) {
        if (program.hasSurrogate(type)) {
            return false;
        }
        Class<?> c;
        try {
            c = Class.forName(type.replace('/', '.'), false, ClassLoader.getPlatformClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
        List<Class<?>> todo = new ArrayList<>(List.of(c));
        for (int i = 0; i < todo.size(); i++) {
            Class<?> k = todo.get(i);
            if (k.isInterface() && crosses(k.getName().replace('.', '/'))) {
                return true;
            }
            if (k.getSuperclass() != null) {
                todo.add(k.getSuperclass());
            }
            todo.addAll(List.of(k.getInterfaces()));
        }
        return false;
    }

    /**
     * Whether a type (internal name) is one of the group's interfaces, as the run's code names it: one of the copies not
     * stepped inside. {@code Hashtable} and {@code Dictionary} count, which {@code Properties} extends.
     */
    private boolean runInterface(String type) {
        if (type.equals(HASHTABLE) || type.equals(DICTIONARY)) {
            return crosses(type.substring(Program.SURROGATE.length())); // Properties' superclasses: SeamsRt.table.
        }
        if (!type.startsWith(Program.SURROGATE) || !crosses(type.substring(Program.SURROGATE.length()))) {
            return false;
        }
        return runInterfaces.computeIfAbsent(type, n -> {
            try {
                return Class.forName(
                                n.substring(Program.SURROGATE.length()).replace('/', '.'),
                                false,
                                ClassLoader.getPlatformClassLoader())
                        .isInterface();
            } catch (ClassNotFoundException | LinkageError e) {
                return false;
            }
        });
    }

    private final Map<String, Boolean> runInterfaces = new HashMap<>();

    private static final String HASHTABLE = Program.SURROGATE + "java/util/Hashtable";
    private static final String DICTIONARY = Program.SURROGATE + "java/util/Dictionary";

    private static InsnList toHost(Type host) {
        InsnList code = new InsnList();
        code.add(new LdcInsnNode(host));
        code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RT, "toHost", TO_HOST, false));
        code.add(new TypeInsnNode(Opcodes.CHECKCAST, host.getInternalName()));
        return code;
    }

    private static InsnList toRun(Type run) {
        InsnList code = new InsnList();
        code.add(new LdcInsnNode(run));
        code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RT, "toRun", TO_HOST, false));
        code.add(new TypeInsnNode(Opcodes.CHECKCAST, run.getInternalName()));
        return code;
    }
}

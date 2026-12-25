package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.ClassFacts.isGuest;
import static nz.rd.determino.internal.sandbox.Hooks.hook;

import java.lang.invoke.VarHandle;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.GeneratorAdapter;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * The JDK's ways to reach memory beside plain fields and arrays: {@code Unsafe} (both), {@code VarHandle}s, and the
 * atomics of {@code java.util.concurrent.atomic} with their field updaters. Each access becomes a site the run's
 * memory model orders, through a hook or a helper method added to the class being rewritten.
 */
final class AtomicCalls {
    private final RewriteContext ctx;
    private final Sites sites;
    private final ClassFacts facts;

    /** Whether a load gave the index, or the offset, of the element that a call of the method being rewritten accesses. */
    java.util.function.Predicate<MethodInsnNode> indexed = call -> false;

    AtomicCalls(RewriteContext ctx) {
        this.ctx = ctx;
        this.sites = ctx.sites;
        this.facts = ctx.facts;
    }

    /**
     * A call of a modelled operation of one of the JDK's atomics (or of a guest subclass of one), in the program's own
     * code, {@code super}'s in a subclass too: rewritten to the run's own, in the operation's mode, the receiver and the
     * arguments boxed. Its site; -1 if it isn't one. A method that a subclass can override ({@code intValue}) isn't one where
     * the call is of {@code super}'s, or of a subclass's own.
     */
    int atomic(MethodNode m, MethodInsnNode call, String where) {
        boolean ofSuper = call.getOpcode() == Opcodes.INVOKESPECIAL;
        String atomic = call.getOpcode() == Opcodes.INVOKESTATIC ? null : atomicKind(call.owner);
        if (atomic != null
                && NUMBERS.contains(call.name)
                && (ofSuper || isGuest(facts.declaring(call.owner, call.name + call.desc, false)))) {
            return -1;
        }
        if (atomic != null
                && !ctx.isSurrogate()
                && !OBJECT_METHODS.contains(call.name)
                && atomicMethod(ATOMICS.get(atomic), call.name + call.desc)) {
            // One modelled operation of the atomic, in its own mode, the receiver and the arguments boxed.
            return atomicCall(m, call, ATOMICS.get(atomic), where);
        }
        return -1;
    }

    private static final Map<String, String> ATOMICS = Map.of(
            "ref",
            "java/util/concurrent/atomic/AtomicReference",
            "int",
            "java/util/concurrent/atomic/AtomicInteger",
            "long",
            "java/util/concurrent/atomic/AtomicLong",
            "bool",
            "java/util/concurrent/atomic/AtomicBoolean",
            "intArray",
            "java/util/concurrent/atomic/AtomicIntegerArray",
            "longArray",
            "java/util/concurrent/atomic/AtomicLongArray",
            "refArray",
            "java/util/concurrent/atomic/AtomicReferenceArray",
            "intUpdater",
            "java/util/concurrent/atomic/AtomicIntegerFieldUpdater",
            "longUpdater",
            "java/util/concurrent/atomic/AtomicLongFieldUpdater",
            "refUpdater",
            "java/util/concurrent/atomic/AtomicReferenceFieldUpdater");

    /** Whether a class is one of the JDK's atomics here (none of them extends another). */
    static boolean isAtomic(String internalName) {
        return ATOMICS.containsValue(internalName);
    }

    /** Whether {@code owner}, by its internal name, is one of the JDK's atomics and the method a modelled operation of it. */
    static boolean isOperation(String owner, String name, String desc) {
        return isAtomic(owner) && !OBJECT_METHODS.contains(name) && atomicMethod(owner, name + desc);
    }

    /** Which of the JDK's atomics a class is (itself, or a guest subclass of one), or null. */
    private String atomicKind(String internalName) {
        for (String c = internalName; c != null; c = facts.superName(c)) {
            for (Map.Entry<String, String> e : ATOMICS.entrySet()) {
                if (e.getValue().equals(c)) {
                    return e.getKey();
                }
            }
            if (!isGuest(c)) {
                return null;
            }
            facts.fieldsOf(c);
        }
        return null;
    }

    /** VarHandle's access modes that are modelled: the rest are calls like any other. */
    static final Set<String> VAR_HANDLE_MODES = varHandleModes();

    private static Set<String> varHandleModes() {
        Set<String> out = new HashSet<>();
        for (VarHandle.AccessMode mode : VarHandle.AccessMode.values()) {
            out.add(mode.methodName());
        }
        return out;
    }

    /**
     * A VarHandle access is signature-polymorphic, so no one hook fits: the call goes to a method added to this class,
     * with the call's own descriptor, that boxes the arguments for {@code AtomicsRt.varHandle} and names the site: returned.
     */
    int varHandle(ClassNode cn, MethodNode m, MethodInsnNode call, String where) {
        String desc = "(Ljava/lang/invoke/VarHandle;" + call.desc.substring(1);
        String name = "$determino$vh" + ctx.helpers().size();
        MethodNode h = new MethodNode(
                Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, name, desc, null, null);
        GeneratorAdapter g = new GeneratorAdapter(h, h.access, name, desc);
        Type[] args = Type.getArgumentTypes(call.desc);
        Type object = Type.getType(Object.class);
        g.loadArg(0);
        g.push(call.name);
        g.push(args.length);
        g.newArray(object);
        for (int i = 0; i < args.length; i++) {
            g.dup();
            g.push(i);
            g.loadArg(i + 1);
            g.box(args[i]);
            g.arrayStore(object);
        }
        int site = sites.call("java.lang.invoke.VarHandle", call.name, where, ctx.className());
        g.push(site);
        g.invokeStatic(
                Type.getType(AtomicsRt.class),
                new org.objectweb.asm.commons.Method(
                        "varHandle",
                        "(Ljava/lang/invoke/VarHandle;Ljava/lang/String;[Ljava/lang/Object;I)Ljava/lang/Object;"));
        Type ret = Type.getReturnType(call.desc);
        if (ret.getSort() == Type.VOID) {
            g.pop();
        } else {
            if (ret.getSort() >= Type.INT && ret.getSort() <= Type.DOUBLE) {
                g.invokeStatic(
                        Type.getType(AtomicsRt.class),
                        new org.objectweb.asm.commons.Method("number", "(Ljava/lang/Object;)Ljava/lang/Object;"));
            }
            g.unbox(ret);
        }
        g.returnValue();
        g.endMethod();
        ctx.helpers().add(h);
        m.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, cn.name, name, desc, ctx.isInterface()));
        return site;
    }

    static final String INTERNAL_UNSAFE = "jdk/internal/misc/Unsafe";

    /**
     * {@code jdk.internal.misc.Unsafe}, as the JDK's own classes use it: a copy outside java.base can't reach it,
     * and it mustn't act unseen anyway. {@code getUnsafe()} becomes null (any reference type to the verifier), and
     * each call on it the hook of the same name, the null receiver first. One with no hook fails when reached.
     */
    boolean internalUnsafe(MethodNode m, MethodInsnNode call) {
        if (!call.owner.equals(INTERNAL_UNSAFE)) {
            return false;
        }
        if (call.name.equals("getUnsafe")) {
            m.instructions.set(call, new InsnNode(Opcodes.ACONST_NULL));
            return true;
        }
        String desc = "(Ljava/lang/Object;" + call.desc.substring(1);
        if (!ctx.isSurrogate()) {
            // The program's own code (a library's Unsafe facade): real offsets, as with sun.misc.Unsafe. An access is a
            // field's, an element's, or (wide, off-heap) real memory's; anything else is made for real.
            if (call.getOpcode() == Opcodes.INVOKESTATIC) {
                realUnsafeCall(m, call, call.desc, false);
            } else if (UnsafeAccess.unsafeAccessMode(UnsafeAccess.sunToInternal(call.name)) != null
                            && call.desc.startsWith("(Ljava/lang/Object;J")
                    || UnsafeAccess.unalignedAccess(call.name, call.desc)) {
                unsafeAccess(m, call, desc, "sunUnsafeAccess");
            } else {
                realUnsafeCall(m, call, desc, true);
            }
            return true;
        }
        if (Hooks.has(UnsafeRt.class, "unsafe_" + call.name, desc)) {
            m.instructions.set(call, hook(UnsafeRt.class, "unsafe_" + call.name, desc));
        } else if (Hooks.has(UnsafeRt.class, "unsafe_" + call.name + "Long", desc)) {
            // A method whose return type a later JDK widened to long (arrayBaseOffset in JDK 25): its own hook.
            m.instructions.set(call, hook(UnsafeRt.class, "unsafe_" + call.name + "Long", desc));
        } else if (UnsafeAccess.unsafeAccessMode(call.name) != null && call.desc.startsWith("(Ljava/lang/Object;J")) {
            unsafeAccess(m, call, desc, "unsafeAccess");
        } else {
            InsnList before = new InsnList();
            before.add(new LdcInsnNode("jdk.internal.misc.Unsafe." + call.name + call.desc + " (not modelled)"));
            before.add(hook(Rt.class, "unsupported", "(Ljava/lang/String;)V"));
            m.instructions.insertBefore(call, before);
        }
        return true;
    }

    /**
     * A memory access through {@code Unsafe} (a get, put, compare-and-set, exchange or get-and-update of any type
     * and mode): the call goes to a method added to this class, with the call's own descriptor and the null
     * receiver first, that boxes the arguments for {@code UnsafeRt.unsafeAccess}. Its name says the rest.
     */
    private void unsafeAccess(MethodNode m, MethodInsnNode call, String desc, String access) {
        String rtMethod = indexed.test(call) ? access + "Indexed" : access;
        String name = "$determino$" + rtMethod + "$" + call.name + "$" + Integer.toHexString(call.desc.hashCode());
        String owner = ctx.className();
        boolean exists = false;
        for (MethodNode h : ctx.helpers()) {
            exists |= h.name.equals(name);
        }
        if (!exists) {
            MethodNode h = new MethodNode(
                    Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, name, desc, null, null);
            GeneratorAdapter g = new GeneratorAdapter(h, h.access, name, desc);
            Type[] args = Type.getArgumentTypes(call.desc);
            Type object = Type.getType(Object.class);
            g.push(call.name);
            g.push(args.length);
            g.newArray(object);
            for (int i = 0; i < args.length; i++) {
                g.dup();
                g.push(i);
                g.loadArg(i + 1);
                g.box(args[i]);
                g.arrayStore(object);
            }
            g.invokeStatic(
                    Type.getType(UnsafeRt.class),
                    new org.objectweb.asm.commons.Method(
                            rtMethod, "(Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;"));
            Type ret = Type.getReturnType(call.desc);
            if (ret.getSort() == Type.VOID) {
                g.pop();
            } else {
                g.unbox(ret);
            }
            g.returnValue();
            g.endMethod();
            ctx.helpers().add(h);
        }
        m.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, owner, name, desc, ctx.isInterface()));
    }

    /**
     * {@code sun.misc.Unsafe}, as libraries use it (lock-free queues, off-heap buffers): its offsets stay real, since
     * the code does arithmetic on them, and each memory access goes to {@code UnsafeRt.sunUnsafeAccess}, which finds
     * the field or element an (object, offset) is. Fences are steps, and so is what fills or copies memory
     * ({@link UnsafeAccess#memory}). Everything else (offsets, sizes) runs as it is.
     */
    boolean sunUnsafe(MethodNode m, MethodInsnNode call) {
        if (!call.owner.equals("sun/misc/Unsafe") || call.getOpcode() != Opcodes.INVOKEVIRTUAL) {
            return false;
        }
        String desc = "(Ljava/lang/Object;" + call.desc.substring(1);
        if (call.name.endsWith("Fence") && call.desc.equals("()V")) {
            m.instructions.set(call, hook(UnsafeRt.class, "unsafe_" + call.name, desc));
            return true;
        }
        if (call.name.equals("ensureClassInitialized")) { // JDK 22 took it out.
            m.instructions.set(call, hook(UnsafeRt.class, "sunEnsureClassInitialized", desc));
            return true;
        }
        if (UnsafeAccess.unsafeAccessMode(UnsafeAccess.sunToInternal(call.name)) != null
                && call.desc.startsWith("(Ljava/lang/Object;J")) {
            unsafeAccess(m, call, desc, "sunUnsafeAccess");
            return true;
        }
        if ((call.name.startsWith("get") || call.name.startsWith("put"))
                && call.desc.startsWith("(J")
                && (call.desc.startsWith("(J)")
                        || call.desc.endsWith(")V") && Type.getArgumentTypes(call.desc).length == 2)) {
            // An address alone (getLong(address), putLong(address, x)): as the access with a null base.
            addressAccess(m, call);
            return true;
        }
        if (call.name.equals("copyMemory") && call.desc.equals("(Ljava/lang/Object;JLjava/lang/Object;JJ)V")) {
            m.instructions.set(
                    call,
                    hook(
                            UnsafeRt.class,
                            "sunCopyMemory",
                            "(Ljava/lang/Object;Ljava/lang/Object;JLjava/lang/Object;JJ)V"));
            return true;
        }
        if (UnsafeAccess.memoryCall(call.name)) {
            realUnsafeCall(m, call, desc, true);
            return true;
        }
        return false;
    }

    /** {@code sun.misc.Unsafe}'s address-only access: a helper that makes it {@code (null, address, ...)} for {@code UnsafeRt.sunUnsafeAccess}. */
    private void addressAccess(MethodNode m, MethodInsnNode call) {
        String desc = "(Ljava/lang/Object;" + call.desc.substring(1);
        String name = "$determino$address$" + call.name + "$" + Integer.toHexString(call.desc.hashCode());
        boolean exists = false;
        for (MethodNode h : ctx.helpers()) {
            exists |= h.name.equals(name) && h.desc.equals(desc);
        }
        if (!exists) {
            MethodNode h = new MethodNode(
                    Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, name, desc, null, null);
            GeneratorAdapter g = new GeneratorAdapter(h, h.access, name, desc);
            Type[] args = Type.getArgumentTypes(desc);
            g.push(call.name);
            g.push(args.length);
            g.newArray(Type.getType(Object.class));
            g.dup();
            g.push(0);
            g.visitInsn(Opcodes.ACONST_NULL);
            g.arrayStore(Type.getType(Object.class));
            for (int i = 1; i < args.length; i++) {
                g.dup();
                g.push(i);
                g.loadArg(i);
                g.box(args[i]);
                g.arrayStore(Type.getType(Object.class));
            }
            g.invokeStatic(
                    Type.getType(UnsafeRt.class),
                    new org.objectweb.asm.commons.Method(
                            "sunUnsafeAccess", "(Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;"));
            Type r = Type.getReturnType(desc);
            if (r.getSort() == Type.VOID) {
                g.pop();
            } else {
                g.unbox(r);
            }
            g.returnValue();
            g.endMethod();
            ctx.helpers().add(h);
        }
        m.instructions.set(
                call, new MethodInsnNode(Opcodes.INVOKESTATIC, ctx.className(), name, desc, ctx.isInterface()));
    }

    /** A forwarded Unsafe call that isn't a memory access: made for real, through {@link UnsafeRt#internalUnsafe}. */
    private void realUnsafeCall(MethodNode m, MethodInsnNode call, String desc, boolean receiver) {
        String params = call.desc.substring(1, call.desc.indexOf(')'));
        String name = "$determino$realUnsafe$" + call.name + "$" + Integer.toHexString(desc.hashCode())
                + (receiver ? "" : "$static");
        boolean exists = false;
        for (MethodNode h : ctx.helpers()) {
            exists |= h.name.equals(name) && h.desc.equals(desc);
        }
        if (!exists) {
            MethodNode h = new MethodNode(
                    Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, name, desc, null, null);
            GeneratorAdapter g = new GeneratorAdapter(h, h.access, name, desc);
            Type[] args = Type.getArgumentTypes(desc);
            g.push(call.name);
            g.push(params);
            int first = receiver ? 1 : 0;
            g.push(args.length - first);
            g.newArray(Type.getType(Object.class));
            for (int i = first; i < args.length; i++) {
                g.dup();
                g.push(i - first);
                g.loadArg(i);
                g.box(args[i]);
                g.arrayStore(Type.getType(Object.class));
            }
            g.invokeStatic(
                    Type.getType(UnsafeRt.class),
                    new org.objectweb.asm.commons.Method(
                            "internalUnsafe",
                            "(Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;"));
            Type ret = Type.getReturnType(desc);
            if (ret.getSort() == Type.VOID) {
                g.pop();
            } else {
                g.unbox(ret);
            }
            g.returnValue();
            g.endMethod();
            ctx.helpers().add(h);
        }
        m.instructions.set(
                call, new MethodInsnNode(Opcodes.INVOKESTATIC, ctx.className(), name, desc, ctx.isInterface()));
    }

    /** The atomics' methods that aren't final. */
    static final Set<String> NUMBERS = Set.of("intValue", "longValue", "floatValue", "doubleValue");

    private static final Set<String> OBJECT_METHODS = Set.of("toString", "hashCode", "equals", "getClass");

    private static final Map<String, Set<String>> ATOMIC_METHODS = new ConcurrentHashMap<>();

    /** Whether the JDK's atomic class has this public method (not one of a subclass of the program's own). */
    private static boolean atomicMethod(String base, String nameDesc) {
        return ATOMIC_METHODS
                .computeIfAbsent(base, b -> {
                    Set<String> out = new HashSet<>();
                    try {
                        for (Method m : Class.forName(b.replace('/', '.')).getMethods()) {
                            if (m.getDeclaringClass().getName().startsWith("java.util.concurrent.atomic.")
                                    && !Modifier.isStatic(m.getModifiers())) {
                                out.add(m.getName() + Type.getMethodDescriptor(m));
                            }
                        }
                    } catch (ClassNotFoundException e) {
                        // none
                    }
                    return out;
                })
                .contains(nameDesc);
    }

    /** A call on one of the JDK's atomics: to a helper of the call's shape that boxes it for {@code AtomicsRt.atomicOp}. */
    private int atomicCall(MethodNode m, MethodInsnNode call, String base, String where) {
        String ret = call.desc.substring(call.desc.indexOf(')') + 1);
        String desc = "(L" + base + ";" + call.desc.substring(1, call.desc.indexOf(')')) + "I)" + ret;
        String name = "$determino$atomic$" + call.name + "$" + Integer.toHexString((base + call.desc).hashCode());
        boolean exists = false;
        for (MethodNode h : ctx.helpers()) {
            exists |= h.name.equals(name) && h.desc.equals(desc);
        }
        if (!exists) {
            MethodNode h = new MethodNode(
                    Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, name, desc, null, null);
            GeneratorAdapter g = new GeneratorAdapter(h, h.access, name, desc);
            Type[] args = Type.getArgumentTypes(desc);
            g.loadArg(0);
            g.loadArg(args.length - 1);
            g.push(call.name);
            g.push(call.desc);
            g.push(args.length - 2);
            g.newArray(Type.getType(Object.class));
            for (int i = 1; i < args.length - 1; i++) {
                g.dup();
                g.push(i - 1);
                g.loadArg(i);
                g.box(args[i]);
                g.arrayStore(Type.getType(Object.class));
            }
            g.invokeStatic(
                    Type.getType(AtomicsRt.class),
                    new org.objectweb.asm.commons.Method(
                            "atomicOp",
                            "(Ljava/lang/Object;ILjava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;"));
            Type r = Type.getReturnType(desc);
            if (r.getSort() == Type.VOID) {
                g.pop();
            } else {
                g.unbox(r);
            }
            g.returnValue();
            g.endMethod();
            ctx.helpers().add(h);
        }
        InsnList code = new InsnList();
        int site = sites.call(base.replace('/', '.'), call.name, where, ctx.className());
        code.add(new LdcInsnNode(site));
        code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, ctx.className(), name, desc, ctx.isInterface()));
        m.instructions.insert(call, code);
        m.instructions.remove(call);
        return site;
    }

    /**
     * {@code Atomic*FieldUpdater.newUpdater}: made here, in the program's class (it checks its caller's access), then
     * recorded with the field it updates.
     */
    void newUpdater(MethodNode m, MethodInsnNode call) {
        String name = "$determino$newUpdater$" + Integer.toHexString((call.owner + call.desc).hashCode());
        boolean exists = false;
        for (MethodNode h : ctx.helpers()) {
            exists |= h.name.equals(name) && h.desc.equals(call.desc);
        }
        if (!exists) {
            MethodNode h = new MethodNode(
                    Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, name, call.desc, null, null);
            GeneratorAdapter g = new GeneratorAdapter(h, h.access, name, call.desc);
            Type[] args = Type.getArgumentTypes(call.desc);
            g.loadArgs();
            h.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, call.owner, call.name, call.desc, false));
            g.dup();
            g.loadArg(0);
            g.loadArg(args.length - 1);
            g.invokeStatic(
                    Type.getType(AtomicsRt.class),
                    new org.objectweb.asm.commons.Method(
                            "updaterCreated", "(Ljava/lang/Object;Ljava/lang/Class;Ljava/lang/String;)V"));
            g.returnValue();
            g.endMethod();
            ctx.helpers().add(h);
        }
        m.instructions.set(
                call, new MethodInsnNode(Opcodes.INVOKESTATIC, ctx.className(), name, call.desc, ctx.isInterface()));
    }
}

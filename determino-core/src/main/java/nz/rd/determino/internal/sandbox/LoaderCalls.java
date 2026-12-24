package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Hooks.hook;

import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * The calls that load, define or look up classes and class loaders: each class comes to the run rewritten, and each
 * loader the program makes has the run's as its parent.
 */
final class LoaderCalls {
    private final RewriteContext ctx;
    private final ClassFacts facts;

    LoaderCalls(RewriteContext ctx) {
        this.ctx = ctx;
        this.facts = ctx.facts;
    }

    private static final Set<String> LOADS =
            Set.of("loadClass(Ljava/lang/String;)", "loadClass(Ljava/lang/String;Z)", "findClass(Ljava/lang/String;)");

    /** Whether a method is a program's class loader's part in loading a class, which the JVM and the JDK's loaders call. */
    boolean loadsClasses(ClassNode cn, MethodNode m) {
        return (m.access & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0
                && LOADS.contains(m.name + m.desc.substring(0, m.desc.indexOf(')') + 1))
                && !ctx.isSurrogate()
                && facts.isClassLoader(cn.name);
    }

    static InsnList loading(MethodNode m, String hook) {
        InsnList code = new InsnList();
        code.add(new VarInsnNode(Opcodes.ALOAD, 0));
        code.add(new LdcInsnNode(m.name));
        code.add(hook(ClassesRt.class, hook, "(Ljava/lang/ClassLoader;Ljava/lang/String;)V"));
        return code;
    }

    /** The program's own call of a class loader's {@code loadClass} or {@code findClass}: {@link ClassesRt#loads}. */
    void asksLoader(MethodNode m, MethodInsnNode call) {
        if (call.getOpcode() != Opcodes.INVOKEVIRTUAL
                || !LOADS.contains(call.name + call.desc.substring(0, call.desc.indexOf(')') + 1))
                || !facts.isClassLoader(call.owner)) {
            return;
        }
        InsnList code = new InsnList();
        boolean resolve = call.desc.contains("Z)");
        int flag = resolve ? m.maxLocals++ : -1;
        if (resolve) {
            code.add(new VarInsnNode(Opcodes.ISTORE, flag));
        }
        code.add(new InsnNode(Opcodes.DUP2));
        code.add(new InsnNode(Opcodes.POP));
        code.add(new LdcInsnNode(call.name));
        code.add(hook(ClassesRt.class, "loads", "(Ljava/lang/ClassLoader;Ljava/lang/String;)V"));
        if (resolve) {
            code.add(new VarInsnNode(Opcodes.ILOAD, flag));
        }
        m.instructions.insertBefore(call, code);
    }

    private static final Set<String> JDK_LOADERS =
            Set.of("java/lang/ClassLoader", "java/security/SecureClassLoader", "java/net/URLClassLoader");

    private static final String LOADER = "Ljava/lang/ClassLoader;";

    /**
     * A class loader the program makes, by {@code new}, {@code super(..)} or {@code URLClassLoader.newInstance}: its
     * parent reaches the run ({@link ClassesRt#parent}); with none named, it is the run's system class loader. And {@code
     * getParent()} gives the program's own idea of it.
     */
    void makesLoader(MethodNode m, MethodInsnNode call) {
        if (call.getOpcode() == Opcodes.INVOKEVIRTUAL
                && call.name.equals("getParent")
                && call.desc.equals("()" + LOADER)
                && facts.isClassLoader(call.owner)) {
            m.instructions.insert(call, hook(ClassesRt.class, "parentGiven", "(" + LOADER + ")" + LOADER));
            return;
        }
        boolean url = call.owner.equals("java/net/URLClassLoader");
        if (!JDK_LOADERS.contains(call.owner)
                || !call.name.equals("<init>") && !(url && call.name.equals("newInstance"))) {
            return;
        }
        InsnList before = new InsnList();
        int at = call.desc.indexOf(LOADER);
        if (at < 0) {
            before.add(hook(ClassesRt.class, "systemParent", "()" + LOADER));
            call.desc = call.desc.replace(")", LOADER + ")");
        }
        boolean last = call.desc.contains(LOADER + ")");
        if (!last) {
            before.add(new InsnNode(Opcodes.SWAP)); // The URLStreamHandlerFactory after it.
        }
        before.add(new InsnNode(url ? Opcodes.ICONST_1 : Opcodes.ICONST_0));
        before.add(hook(ClassesRt.class, "parent", "(" + LOADER + "Z)" + LOADER));
        if (!last) {
            before.add(new InsnNode(Opcodes.SWAP));
        }
        m.instructions.insertBefore(call, before);
    }

    private static final Set<String> LOADER_DEFINES = Set.of(
            "defineClass([BII)Ljava/lang/Class;",
            "defineClass(Ljava/lang/String;[BII)Ljava/lang/Class;",
            "defineClass(Ljava/lang/String;[BIILjava/security/ProtectionDomain;)Ljava/lang/Class;",
            "defineClass(Ljava/lang/String;Ljava/nio/ByteBuffer;Ljava/security/ProtectionDomain;)Ljava/lang/Class;",
            "defineClass(Ljava/lang/String;[BIILjava/security/CodeSource;)Ljava/lang/Class;",
            "defineClass(Ljava/lang/String;Ljava/nio/ByteBuffer;Ljava/security/CodeSource;)Ljava/lang/Class;");

    private static final Set<String> LOOKUP_DEFINES = Set.of(
            "defineClass([B)Ljava/lang/Class;",
            "defineHiddenClass([BZ[Ljava/lang/invoke/MethodHandles$Lookup$ClassOption;)Ljava/lang/invoke/MethodHandles$Lookup;",
            "defineHiddenClassWithClassData([BLjava/lang/Object;Z[Ljava/lang/invoke/MethodHandles$Lookup$ClassOption;)Ljava/lang/invoke/MethodHandles$Lookup;");

    /**
     * A class defined from bytes at run time: a class loader's {@code defineClass} (the program's own loader, or
     * ByteBuddy's, cglib's, Javassist's), {@code Lookup.defineClass} or {@code defineHiddenClass}. Its bytes are
     * rewritten on the way ({@code ClassesRt.definedClass}), like a class the program loads: its fields are locations
     * and its monitors steps, not code that runs unseen. The call stays, and is the step it was; the bytes it is given
     * are the rewritten ones (the arguments after them held in fresh locals meanwhile). Classes the JDK makes itself (a
     * {@code Proxy}'s, a lambda's) aren't: their code only calls the program's own, which is. A class loader's {@code
     * defineClass} through a method handle isn't either (it needs java.lang opened to the program).
     */
    void definesClass(MethodNode m, MethodInsnNode call) {
        String sig = call.name + call.desc;
        if (call.getOpcode() == Opcodes.INVOKEVIRTUAL
                && call.owner.equals("java/lang/reflect/Method")
                && sig.equals("invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;")) {
            // By reflection (libraries that also run where Lookup.defineClass doesn't exist): the same, on the
            // arguments, when the method is one of these (ClassesRt.definedClassArguments). The call stays the
            // program's.
            int args = m.maxLocals++;
            InsnList code = new InsnList();
            code.add(new VarInsnNode(Opcodes.ASTORE, args));
            code.add(new InsnNode(Opcodes.DUP2));
            code.add(new VarInsnNode(Opcodes.ALOAD, args));
            code.add(hook(
                    ClassesRt.class,
                    "definedClassArguments",
                    "(Ljava/lang/reflect/Method;Ljava/lang/Object;[Ljava/lang/Object;)[Ljava/lang/Object;"));
            m.instructions.insertBefore(call, code);
            return;
        }
        if (call.getOpcode() == Opcodes.INVOKEVIRTUAL
                && call.owner.equals("java/lang/invoke/MethodHandles$Lookup")
                && (sig.equals(
                                "findVirtual(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;")
                        || sig.equals("unreflect(Ljava/lang/reflect/Method;)Ljava/lang/invoke/MethodHandle;"))) {
            // A handle on Lookup.defineClass or defineHiddenClass: one that rewrites the bytes first
            // (ClassesRt.definingClass).
            m.instructions.insert(
                    call,
                    hook(
                            ClassesRt.class,
                            "definingClass",
                            "(Ljava/lang/invoke/MethodHandle;)Ljava/lang/invoke/MethodHandle;"));
            return;
        }
        if (!(call.owner.equals("java/lang/invoke/MethodHandles$Lookup") && LOOKUP_DEFINES.contains(sig)
                || call.getOpcode() != Opcodes.INVOKESTATIC
                        && LOADER_DEFINES.contains(sig)
                        && facts.isClassLoader(call.owner))) {
            return;
        }
        Type[] args = Type.getArgumentTypes(call.desc);
        int bytes = 0;
        while (!args[bytes].getDescriptor().equals("[B")
                && !args[bytes].getDescriptor().equals("Ljava/nio/ByteBuffer;")) {
            bytes++;
        }
        boolean buffer = args[bytes].getSort() == Type.OBJECT;
        boolean slice = !buffer
                && bytes + 2 < args.length
                && args[bytes + 1] == Type.INT_TYPE
                && args[bytes + 2] == Type.INT_TYPE;
        int after = slice ? bytes + 3 : bytes + 1;
        InsnList code = new InsnList();
        Operands held = Operands.take(m, args, after, code);
        if (slice) {
            // The slice's bytes, rewritten, as a whole array: (bytes, 0, bytes.length).
            code.add(hook(ClassesRt.class, "definedClass", "([BII)[B"));
            code.add(new InsnNode(Opcodes.DUP));
            code.add(new InsnNode(Opcodes.ICONST_0));
            code.add(new InsnNode(Opcodes.SWAP));
            code.add(new InsnNode(Opcodes.ARRAYLENGTH));
        } else if (buffer) {
            code.add(hook(ClassesRt.class, "definedClass", "(Ljava/nio/ByteBuffer;)Ljava/nio/ByteBuffer;"));
        } else {
            code.add(hook(ClassesRt.class, "definedClass", "([B)[B"));
        }
        held.back(code);
        m.instructions.insertBefore(call, code);
    }
}

package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.ClassFacts.isGuest;
import static nz.rd.determino.internal.sandbox.Hooks.hook;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.GeneratorAdapter;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

/**
 * What {@code invokedynamic} makes: lambdas, method references to the JDK's code, string and record methods, switches on
 * patterns. Their classes and calls are the run's, with the same names in every process.
 */
final class Lambdas {
    private final RewriteContext ctx;
    private final Program program;
    private final Sites sites;
    private final ClassFacts facts;
    private final JdkCalls jdk;

    Lambdas(RewriteContext ctx, JdkCalls jdk) {
        this.jdk = jdk;
        this.ctx = ctx;
        this.program = ctx.program;
        this.sites = ctx.sites;
        this.facts = ctx.facts;
    }

    /** What {@link #methodReferences} names a method it adds: this, a number, and the method that has the reference. */
    private static final String REFERENCE = "$determino$ref$";

    /** The method of the program's that {@code method} stands in for in a report: the one with the reference, or itself. */
    static String written(String method) {
        return method.startsWith(REFERENCE) ? method.substring(method.indexOf('$', REFERENCE.length()) + 1) : method;
    }

    private static final String LAMBDA_FACTORY = "java/lang/invoke/LambdaMetafactory";

    /**
     * A method reference to the JDK's code ({@code LockSupport::park}, {@code lock::notify}, {@code Thread::new}) is called from a lambda
     * class nobody rewrites: the reference is pointed instead at a method added here that makes the same call as an
     * ordinary instruction, at the reference's line, which is then rewritten like any other. Returned, not yet added or rewritten.
     */
    List<MethodNode> methodReferences(ClassNode cn) {
        List<MethodNode> out = new ArrayList<>();
        Map<String, String> made = new HashMap<>();
        Map<String, Handle> serializable = new java.util.TreeMap<>();
        for (MethodNode m : cn.methods) {
            int line = 0;
            for (AbstractInsnNode insn : m.instructions) {
                if (insn instanceof LineNumberNode l) {
                    line = l.line;
                }
                if (!(insn instanceof InvokeDynamicInsnNode indy)
                        || !indy.bsm.getOwner().equals(LAMBDA_FACTORY)
                        || indy.bsmArgs.length < 3
                        || !(indy.bsmArgs[1] instanceof Handle impl)) {
                    continue;
                }
                int tag = impl.getTag();
                // A reference through one of the program's own classes to a method it inherits from the JDK (w::start,
                // w a
                // Thread subclass) is a reference to the JDK's method all the same: the call must be a rewritten one.
                boolean inherited = SiteRewriter.isGuest(impl.getOwner())
                        && tag == Opcodes.H_INVOKEVIRTUAL
                        && (facts.isThread(impl.getOwner()) || facts.isA(impl.getOwner(), "java/io/File"));
                // An interface's static method: the call may run the interface's static initialiser, a step
                // (ClassInit).
                boolean initialises = tag == Opcodes.H_INVOKESTATIC
                        && impl.isInterface()
                        && !impl.getOwner().equals(cn.name);
                // A copy that isn't stepped inside (a queue's offer) is called with a step, as the JDK's own code is.
                boolean unstepped = impl.getOwner().startsWith(Program.SURROGATE)
                        && !program.view(impl.getOwner()).steppedInside();
                // So is a library's, and what the program's class has from it, or from such a copy (mine::put).
                boolean library = tag >= Opcodes.H_INVOKEVIRTUAL
                        && tag != Opcodes.H_INVOKESPECIAL
                        && tag != Opcodes.H_NEWINVOKESPECIAL
                        && jdk.refersOutside(
                                tag == Opcodes.H_INVOKESTATIC
                                        ? Opcodes.INVOKESTATIC
                                        : tag == Opcodes.H_INVOKEINTERFACE
                                                ? Opcodes.INVOKEINTERFACE
                                                : Opcodes.INVOKEVIRTUAL,
                                impl.getOwner(),
                                impl.getName(),
                                impl.getDesc(),
                                impl.isInterface());
                if (!inherited && !initialises && !unstepped && !library && SiteRewriter.isGuest(impl.getOwner())
                        || impl.getOwner().startsWith(Program.SURROGATE) && !unstepped
                        || impl.getOwner().startsWith("[")
                        || tag == Opcodes.H_INVOKESPECIAL
                        || tag > Opcodes.H_INVOKEINTERFACE
                        || tag < Opcodes.H_INVOKEVIRTUAL
                        || !facts.typeAccessible(impl.getOwner())) {
                    continue;
                }
                boolean isStatic = tag == Opcodes.H_INVOKESTATIC;
                boolean isNew = tag == Opcodes.H_NEWINVOKESPECIAL;
                // A bound receiver is passed as what it was captured as (a subclass, for w::start): the factory wants
                // the
                // helper's first parameter to be exactly that.
                Type[] captured = Type.getArgumentTypes(indy.desc);
                boolean bound = !isStatic && !isNew && captured.length > 0 && captured[0].getSort() == Type.OBJECT;
                String receiver = bound ? captured[0].getInternalName() : impl.getOwner();
                String desc = isStatic
                        ? impl.getDesc()
                        : isNew
                                ? impl.getDesc().substring(0, impl.getDesc().length() - 1) + "L" + impl.getOwner() + ";"
                                : "(L" + receiver + ";" + impl.getDesc().substring(1);
                String key = m.name + ":" + line + " " + tag + receiver + ">" + impl.getOwner() + "." + impl.getName() + impl.getDesc();
                String name = made.get(key);
                if (name == null) {
                    String in = switch (m.name) {
                        case "<init>" -> "new"; // As a method can't be named.
                        case "<clinit>" -> "static";
                        default -> m.name;
                    };
                    name = REFERENCE + made.size() + "$" + in;
                    made.put(key, name);
                    MethodNode h = new MethodNode(
                            Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, name, desc, null, null);
                    GeneratorAdapter g = new GeneratorAdapter(h, h.access, name, desc);
                    if (isNew) {
                        h.instructions.add(new TypeInsnNode(Opcodes.NEW, impl.getOwner()));
                        h.instructions.add(new InsnNode(Opcodes.DUP));
                    }
                    LabelNode start = new LabelNode();
                    h.instructions.add(start);
                    h.instructions.add(new LineNumberNode(line, start));
                    g.loadArgs();
                    // The call is made on the receiver's type, as an ordinary call site's is: javac names the method's
                    // declaring class in a reference to an inherited one (a channel's close, declared in
                    // AbstractInterruptibleChannel), and a copy of the receiver's class isn't that JDK class. The
                    // instruction is then the receiver's kind: a class receiver of an interface's default method
                    // (c::isEmpty, c a CharSequence class) is called with INVOKEVIRTUAL.
                    boolean itf = bound && !receiver.equals(impl.getOwner())
                            ? facts.isInterface(receiver)
                            : impl.isInterface();
                    int op = isNew
                            ? Opcodes.INVOKESPECIAL
                            : isStatic ? Opcodes.INVOKESTATIC : itf ? Opcodes.INVOKEINTERFACE : Opcodes.INVOKEVIRTUAL;
                    h.instructions.add(new MethodInsnNode(op, receiver, impl.getName(), impl.getDesc(), itf));
                    g.returnValue();
                    g.endMethod();
                    out.add(h);
                }
                indy.bsmArgs[1] = new Handle(
                        Opcodes.H_INVOKESTATIC, cn.name, name, desc, (cn.access & Opcodes.ACC_INTERFACE) != 0);
                if (indy.bsmArgs.length > 3
                        && indy.bsmArgs[3] instanceof Integer flags
                        && (flags & java.lang.invoke.LambdaMetafactory.FLAG_SERIALIZABLE) != 0) {
                    serializable.put(name, impl);
                }
            }
        }
        deserializes(cn, serializable);
        return out;
    }

    /**
     * javac's {@code $deserializeLambda$} finds which of the class's lambdas a serialized one is by the names in the
     * class as written. What was serialized names the rewritten one's: copies of JDK classes, and the methods {@link
     * #methodReferences} added (in {@code references}, with what each stands for). So it asks {@link LinkageRt} for the
     * names, which gives those of the class as written.
     */
    static void deserializes(ClassNode cn, Map<String, Handle> references) {
        for (MethodNode m : cn.methods) {
            if (!m.name.equals("$deserializeLambda$")) {
                continue;
            }
            StringBuilder table = new StringBuilder();
            references.forEach((name, impl) -> table.append(name)
                    .append(' ')
                    .append(impl.getTag())
                    .append(' ')
                    .append(impl.getOwner())
                    .append(' ')
                    .append(impl.getName())
                    .append(' ')
                    .append(impl.getDesc())
                    .append('\n'));
            for (AbstractInsnNode insn : m.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call
                        && call.owner.equals("java/lang/invoke/SerializedLambda")
                        && (call.desc.equals("()I") && call.name.equals("getImplMethodKind")
                                || call.desc.equals("()Ljava/lang/String;"))) {
                    m.instructions.insertBefore(call, new LdcInsnNode(table.toString()));
                    m.instructions.insertBefore(call, new LdcInsnNode(call.name));
                    boolean kind = call.desc.equals("()I");
                    m.instructions.set(
                            call,
                            hook(
                                    LinkageRt.class,
                                    kind ? "serializedKind" : "serializedName",
                                    "(Ljava/lang/invoke/SerializedLambda;Ljava/lang/String;Ljava/lang/String;)"
                                            + (kind ? "I" : "Ljava/lang/String;")));
                }
            }
        }
    }

    /** {@link #copiesLambdas} and {@link #nameLambdas}, if the class links any call site ({@code dynamic}). */
    static void lambdas(ClassNode cn, boolean dynamic) {
        if (dynamic) {
            copiesLambdas(cn);
            nameLambdas(cn);
            copiesSwitches(cn);
            recordHashes(cn);
        }
    }

    /**
     * A record's own {@code hashCode} asks each component for its hash inside the JDK, which for an enum constant, a
     * class or an object without a {@code hashCode} is the host's identity hash: linked by {@link
     * LinkageRt#recordHashCode} instead, which asks as the program's code does.
     */
    private static void recordHashes(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode insn : m.instructions) {
                if (insn instanceof InvokeDynamicInsnNode indy
                        && indy.name.equals("hashCode")
                        && indy.bsm.getOwner().equals("java/lang/runtime/ObjectMethods")) {
                    indy.bsm = new Handle(
                            Opcodes.H_INVOKESTATIC,
                            Type.getInternalName(LinkageRt.class),
                            "recordHashCode",
                            indy.bsm.getDesc(),
                            false);
                }
            }
        }
    }

    /**
     * A record's own {@code toString}, {@code equals} and {@code hashCode} ask each component inside the JDK, unseen: linked by
     * {@link LinkageRt#recordMethod}, which takes a step before one that threads share. The site goes last.
     */
    void recordMethod(InvokeDynamicInsnNode indy, String where) {
        int site = sites.call("java.lang.Record", indy.name, where, ctx.className());
        Object[] args = Arrays.copyOf(indy.bsmArgs, indy.bsmArgs.length + 1);
        System.arraycopy(args, 0, args, 1, indy.bsmArgs.length);
        args[0] = site;
        indy.bsmArgs = args;
        indy.bsm = new Handle(
                Opcodes.H_INVOKESTATIC,
                Type.getInternalName(LinkageRt.class),
                "recordMethod",
                indy.bsm
                        .getDesc()
                        .replace("Ljava/lang/Class;Ljava/lang/String;[", "ILjava/lang/Class;Ljava/lang/String;["),
                false);
    }

    /**
     * Whether a class file's constant pool has a call site ({@code invokedynamic}) or a dynamic constant: a look at
     * each entry's tag, where finding one in the code would go through every instruction.
     */
    static boolean linksDynamically(ClassReader reader, byte[] classFile) {
        for (int i = 1; i < reader.getItemCount(); i++) {
            int at = reader.getItem(i); // Just after the entry's tag; 0 for the slot after a long or double.
            if (at != 0 && (classFile[at - 1] == INVOKE_DYNAMIC_TAG || classFile[at - 1] == DYNAMIC_TAG)) {
                return true;
            }
        }
        return false;
    }

    private static final int DYNAMIC_TAG = 17, INVOKE_DYNAMIC_TAG = 18;

    /**
     * A lambda or method reference of a copy of a JDK class, or one naming a copy (its captured values', its
     * interface's, its method's types): made by {@link LinkageRt#metafactory} instead of the JDK's {@code
     * LambdaMetafactory}, which writes each class's {@code getName} into the lambda's class: a copy's is the JDK
     * class's ({@link Program#isCopy}), and the JVM would link that.
     */
    static void copiesLambdas(ClassNode cn) {
        boolean copy = cn.name.startsWith(Program.SURROGATE);
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode insn : m.instructions) {
                if (insn instanceof InvokeDynamicInsnNode indy
                        && indy.bsm.getOwner().equals(LAMBDA_FACTORY)
                        && (copy || namesCopy(indy))) {
                    indy.bsm = new Handle(
                            Opcodes.H_INVOKESTATIC,
                            Type.getInternalName(LinkageRt.class),
                            indy.bsm.getName(),
                            indy.bsm.getDesc(),
                            false);
                }
            }
        }
    }

    /**
     * Each lambda and method reference of the class, numbered in the order its call site is in the class (from 1):
     * linked through {@link LinkageRt}, which has the run name the lambda's class {@code Owner$$Lambda$n}
     * ({@link LinkageRt#nameLambda}). The number is the class's own, the same in every run, on every machine, whatever
     * the run linked before: a reused loader's lambdas keep the names an earlier run gave them, and a run that
     * links a lambda first gives it the name a run on new classes would.
     */
    static void nameLambdas(ClassNode cn) {
        String linkage = Type.getInternalName(LinkageRt.class);
        int n = 0;
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode insn : m.instructions) {
                if (!(insn instanceof InvokeDynamicInsnNode indy)) {
                    continue;
                }
                String owner = indy.bsm.getOwner();
                String name = indy.bsm.getName();
                boolean copy = owner.equals(linkage);
                if (!copy && !owner.equals(LAMBDA_FACTORY)
                        || !name.equals("metafactory") && !name.equals("altMetafactory")) {
                    continue;
                }
                boolean alt = name.equals("altMetafactory");
                String desc = indy.bsm.getDesc();
                if (!alt) {
                    int close = desc.lastIndexOf(')');
                    desc = desc.substring(0, close) + "I" + desc.substring(close);
                }
                indy.bsm = new Handle(
                        Opcodes.H_INVOKESTATIC,
                        linkage,
                        (copy ? "copy" : "named") + (alt ? "AltMetafactory" : "Metafactory"),
                        desc,
                        false);
                Object[] args = java.util.Arrays.copyOf(indy.bsmArgs, indy.bsmArgs.length + 1);
                args[args.length - 1] = ++n;
                indy.bsmArgs = args;
            }
        }
    }

    /**
     * A {@code switch} on patterns in a copy of a JDK class, or with a copy among its labels: linked by {@link
     * LinkageRt#typeSwitch} and {@link LinkageRt#enumSwitch}, as the JDK's {@code SwitchBootstraps} finds a label's class by
     * its name: a constant's enum, and from JDK 25 a type.
     */
    private static void copiesSwitches(ClassNode cn) {
        boolean copy = cn.name.startsWith(Program.SURROGATE);
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode insn : m.instructions) {
                if (insn instanceof InvokeDynamicInsnNode indy
                        && indy.bsm.getOwner().equals("java/lang/runtime/SwitchBootstraps")
                        && (copy || namesCopy(indy) || namesConstant(indy))) {
                    indy.bsm = new Handle(
                            Opcodes.H_INVOKESTATIC,
                            Type.getInternalName(LinkageRt.class),
                            indy.bsm.getName(), // typeSwitch or enumSwitch.
                            indy.bsm.getDesc(),
                            false);
                }
            }
        }
    }

    /** Whether a switch has a label made as it links: an enum's constant, its class given by name. */
    private static boolean namesConstant(InvokeDynamicInsnNode indy) {
        for (Object a : indy.bsmArgs) {
            if (a instanceof org.objectweb.asm.ConstantDynamic) {
                return true;
            }
        }
        return false;
    }

    private static boolean namesCopy(InvokeDynamicInsnNode indy) {
        if (indy.desc.contains(Program.SURROGATE)) {
            return true;
        }
        for (Object a : indy.bsmArgs) {
            if (a instanceof Type t && t.getDescriptor().contains(Program.SURROGATE)
                    || a instanceof Handle h
                            && (h.getOwner().startsWith(Program.SURROGATE)
                                    || h.getDesc().contains(Program.SURROGATE))) {
                return true;
            }
        }
        return false;
    }
}

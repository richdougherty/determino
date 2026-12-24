package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.ClassFacts.isGuest;
import static nz.rd.determino.internal.sandbox.Hooks.hook;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

/**
 * Static initialisers, which the run runs itself ({@link ClassInit}), and the statics that a class starts a run with.
 */
final class StaticInits {
    private final RewriteContext ctx;
    private final Program program;
    private final ClassFacts facts;

    StaticInits(RewriteContext ctx) {
        this.ctx = ctx;
        this.program = ctx.program;
        this.facts = ctx.facts;
    }

    /**
     * Where the class's code, as written, uses a host class every run shares (STATELESS) whose static state may
     * change ({@link Program#refusedStateless}): a call, a field, a method reference. Each, once the class is
     * rewritten, ends the run there, naming the class and the field: by then the instruction may have been replaced
     * by a hook of the sandbox's, which is no use of the class.
     */
    List<Runnable> statelessUses(ClassNode cn) {
        List<Runnable> out = new ArrayList<>();
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode insn : m.instructions) {
                String owner = insn instanceof MethodInsnNode call
                        ? call.owner
                        : insn instanceof FieldInsnNode f
                                ? f.owner
                                : insn instanceof InvokeDynamicInsnNode indy
                                        ? Arrays.stream(indy.bsmArgs)
                                                .filter(a -> a instanceof Handle)
                                                .map(a -> ((Handle) a).getOwner())
                                                .filter(o -> program.refusedStateless(o) != null)
                                                .findFirst()
                                                .orElse(null)
                                        : null;
                String why = owner == null ? null : program.refusedStateless(owner);
                if (why != null) {
                    out.add(() -> {
                        if (insn.getPrevious() != null || m.instructions.getFirst() == insn) {
                            Hooks.refuse(m, insn, why);
                        }
                    });
                }
            }
        }
        return out;
    }

    /**
     * Whether a class's static initialiser may write a static that isn't final: it writes one itself, or calls a static
     * method of the class's own, which may.
     */
    static boolean initialiserWritesPlainStatics(ClassNode cn) {
        if (cn.fields.stream().noneMatch(f -> plainStatic(cn, f.name) && !setOnceByInitialiser(cn, f.name))) {
            return false;
        }
        for (MethodNode m : cn.methods) {
            if (!m.name.equals("<clinit>")) {
                continue;
            }
            for (AbstractInsnNode insn : m.instructions) {
                if (insn instanceof FieldInsnNode f
                                && f.getOpcode() == Opcodes.PUTSTATIC
                                && f.owner.equals(cn.name)
                                && plainStatic(cn, f.name)
                        || insn instanceof MethodInsnNode call
                                && call.getOpcode() == Opcodes.INVOKESTATIC
                                && call.owner.equals(cn.name)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * A static of a JDK copy that isn't final, but that only its static initialiser writes, and with nothing of a run:
     * reviewed, by name. {@code ConcurrentHashMap}'s count of processors is final on JDK 21; JDK 25's initialiser sets
     * it in a method of its own ({@code runtimeSetup}). Whether there is one processor alone, for {@code
     * LinkedTransferQueue} (and {@code SynchronousQueue}, on JDK 25), is asked again as a thread waits, and is the same: a
     * loader goes only to runs with as many processors ({@link Program#takeLoader}).
     */
    static boolean setOnceByInitialiser(ClassNode cn, String field) {
        return cn.name.equals(Program.SURROGATE + "java/util/concurrent/ConcurrentHashMap") && field.equals("NCPU")
                || cn.name.equals(Program.SURROGATE + "java/util/concurrent/LinkedTransferQueue$DualNode")
                        && field.equals("isUniprocessor");
    }

    private static boolean plainStatic(ClassNode cn, String name) {
        for (FieldNode f : cn.fields) {
            if (f.name.equals(name)) {
                return (f.access & Opcodes.ACC_STATIC) != 0 && (f.access & Opcodes.ACC_FINAL) == 0;
            }
        }
        return false;
    }

    static boolean hasPlainStatics(ClassNode cn) {
        for (FieldNode f : cn.fields) {
            if ((f.access & Opcodes.ACC_STATIC) != 0 && (f.access & Opcodes.ACC_FINAL) == 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * A JDK copy whose initialiser, the JVM's to run, makes only a constant with nothing of a run in it (reviewed): the
     * selector of no proxy, for every program that uses an {@code HttpClient}.
     */
    private static final String MAKES_A_CONSTANT = Program.SURROGATE + "java/net/http/HttpClient$Builder";

    /** The method that sets a class's statics back to their defaults, for another run ({@link LoaderReset}). */
    static final String RESET = "$determino$reset";

    /**
     * What a class's statics are to a later run on the same loader ({@link ClassReuse}): if its {@code <clinit>} is
     * left to the JVM ({@code jvmInitialiser}) and does something, the JVM won't run it again, so a run that has it
     * run makes the loader one not to reuse; otherwise each static that isn't final gets a plain
     * {@code putstatic} of its default in {@link #RESET}, which the run's initialiser ({@link #INIT_BODY}) then
     * initialises again at the class's first use.
     */
    void statics(ClassNode cn, boolean jvmInitialiser, boolean dynamic) {
        statics(cn, jvmInitialiser, dynamic, f -> false);
    }

    /** As {@link #statics(ClassNode, boolean, boolean)}, but {@link #RESET} leaves the statics that {@code kept} takes. */
    void statics(ClassNode cn, boolean jvmInitialiser, boolean dynamic, Predicate<FieldNode> kept) {
        boolean runsJvmInit = false;
        for (MethodNode m : cn.methods) {
            runsJvmInit |= m.name.equals("<clinit>") && m.instructions.size() > 0;
        }
        runsJvmInit &= jvmInitialiser && !cn.name.equals(MAKES_A_CONSTANT);
        program.classReuse.rewritten(cn, runsJvmInit, dynamic);
        boolean isInterface = (cn.access & Opcodes.ACC_INTERFACE) != 0;
        if (runsJvmInit || isInterface && !program.initialisers.contains(cn.name.replace('/', '.'))) {
            return;
        }
        MethodNode reset = new MethodNode(
                Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, RESET, "()V", null, null);
        for (FieldNode f : cn.fields) {
            if ((f.access & Opcodes.ACC_STATIC) == 0
                    || (isInterface ? f.value != null : (f.access & Opcodes.ACC_FINAL) != 0)) {
                continue;
            }
            if (kept.test(f)) {
                continue;
            }
            switch (f.desc.charAt(0)) {
                case 'J' -> reset.instructions.add(new InsnNode(Opcodes.LCONST_0));
                case 'F' -> reset.instructions.add(new InsnNode(Opcodes.FCONST_0));
                case 'D' -> reset.instructions.add(new InsnNode(Opcodes.DCONST_0));
                case 'L', '[' -> reset.instructions.add(new InsnNode(Opcodes.ACONST_NULL));
                default -> reset.instructions.add(new InsnNode(Opcodes.ICONST_0));
            }
            if (isInterface) {
                reset.instructions.add(FieldSites.interfaceStatic(false, cn.name, f.name, Type.getType(f.desc)));
            } else {
                reset.instructions.add(new FieldInsnNode(Opcodes.PUTSTATIC, cn.name, f.name, f.desc));
            }
        }
        if (reset.instructions.size() > 0) {
            reset.instructions.add(new InsnNode(Opcodes.RETURN));
            cn.methods.add(reset);
            program.classReuse.resettable(cn);
        }
    }

    // ---- class initialisation: the run's, at each active use (JLS 12.4.1) ----

    /**
     * Before an instruction that is an active use of a class of the program's ({@code new}, a static field, a
     * static method), the run's initialisation of it ({@link Machine#initialise}); after {@code Class.forName(name)}
     * and {@code Lookup.ensureInitialized}, of the class they return. Left out where the class is certainly
     * initialised already, or being initialised by this thread: in its own (or its subclass's) constructors and
     * static methods, which initialise it on entry.
     */
    void initialisation(ClassNode cn, MethodNode m, AbstractInsnNode insn) {
        // A static used through a subclass's name is its declaring class's, which alone is initialised (JLS 12.4.1).
        String owner =
                switch (insn.getOpcode()) {
                    case Opcodes.NEW -> ((TypeInsnNode) insn).desc;
                    case Opcodes.GETSTATIC, Opcodes.PUTSTATIC -> {
                        FieldInsnNode f = (FieldInsnNode) insn;
                        yield facts.declaring(f.owner, f.name, true);
                    }
                    case Opcodes.INVOKESTATIC -> {
                        MethodInsnNode c = (MethodInsnNode) insn;
                        // An interface's own (ClassInit.initialiseInterface); a JDK copy's initialiser takes no step.
                        yield !c.itf
                                ? facts.declaring(c.owner, c.name + c.desc, false)
                                : c.owner.startsWith(Program.SURROGATE) ? null : c.owner;
                    }
                    default -> null;
                };
        if (insn instanceof MethodInsnNode call
                && (call.owner.equals("java/lang/Class")
                                && call.name.equals("forName")
                                && call.desc.equals("(Ljava/lang/String;)Ljava/lang/Class;")
                        || call.owner.equals("java/lang/invoke/MethodHandles$Lookup")
                                && call.name.equals("ensureInitialized"))) {
            if (call.owner.equals("java/lang/Class")) {
                m.instructions.insertBefore(
                        insn,
                        hook(
                                ClassesRt.class,
                                "loadName",
                                "(Ljava/lang/String;)Ljava/lang/String;")); // java.util.logging's: the run's
            }
            m.instructions.insert(insn, hook(ClassesRt.class, "initialised", "(Ljava/lang/Class;)Ljava/lang/Class;"));
            return;
        }
        if (owner == null || !SiteRewriter.isGuest(owner)) {
            return;
        }
        boolean entered = ctx.initModelled() && ((m.access & Opcodes.ACC_STATIC) != 0 || m.name.equals("<init>"));
        if (entered && (owner.equals(cn.name) || owner.equals(cn.superName))) {
            return;
        }
        InsnList before = new InsnList();
        if (ctx.castable(Type.getObjectType(owner))) {
            before.add(new LdcInsnNode(Type.getObjectType(owner)));
            before.add(hook(ClassesRt.class, "initialise", "(Ljava/lang/Class;)V"));
        } else {
            // A class that this one can't name declares it, and is used through a public subclass (Kotlin's
            // CollectionsKt).
            String named = insn instanceof FieldInsnNode f ? f.owner : ((MethodInsnNode) insn).owner;
            before.add(new LdcInsnNode(Type.getObjectType(named)));
            before.add(new LdcInsnNode(owner.replace('/', '.')));
            before.add(hook(ClassesRt.class, "initialiseDeclaring", "(Ljava/lang/Class;Ljava/lang/String;)V"));
        }
        if (insn.getOpcode() == Opcodes.NEW) {
            m.instructions.insert(insn, before); // After: a stack map frame may name the NEW by its offset.
        } else {
            m.instructions.insertBefore(insn, before);
        }
    }
}

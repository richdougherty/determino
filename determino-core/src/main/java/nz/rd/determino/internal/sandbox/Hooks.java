package nz.rd.determino.internal.sandbox;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Supplier;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;

/**
 * The calls the rewriter puts into a program's code: a static call of a hook (one of {@link Rt#HOOKS}), the refusal
 * that ends a run at a call the sandbox can't model, and code around a whole method (on entry, and on every way out).
 * Each is built fresh, ready to insert into a method's instructions.
 */
final class Hooks {
    private Hooks() {}

    /** The run's collections and its Reference Handler, inside (a stand-in beside the references it serves). */
    static final String GC = Program.SURROGATE + "java/lang/ref/DeterminoGc";

    /** The hook classes, by internal name. */
    private static final Set<String> OWNERS = owners();

    private static Set<String> owners() {
        Set<String> out = new HashSet<>();
        for (Class<?> c : Rt.HOOKS) {
            out.add(Type.getInternalName(c));
        }
        return out;
    }

    /** Each hook class's public static methods, as name + descriptor. */
    private static final ClassValue<Set<String>> METHODS = new ClassValue<>() {
        @Override
        protected Set<String> computeValue(Class<?> c) {
            Set<String> out = new HashSet<>();
            for (Method m : c.getMethods()) {
                out.add(m.getName() + Type.getMethodDescriptor(m));
            }
            return out;
        }
    };

    /** Whether a call's owner, an internal name, is one of the hook classes. */
    static boolean isHook(String owner) {
        return OWNERS.contains(owner);
    }

    /** Whether the hook class {@code owner} has the hook {@code name}, of descriptor {@code desc}. */
    static boolean has(Class<?> owner, String name, String desc) {
        return METHODS.get(owner).contains(name + desc);
    }

    /** A call of the hook class {@code owner}'s hook {@code name}, of descriptor {@code desc}. */
    static MethodInsnNode hook(Class<?> owner, String name, String desc) {
        return new MethodInsnNode(Opcodes.INVOKESTATIC, Type.getInternalName(owner), name, desc, false);
    }

    /** The run ends here, saying what; the instruction stays (it isn't reached). */
    static void refuse(MethodNode m, AbstractInsnNode call, String what) {
        InsnList before = new InsnList();
        before.add(new LdcInsnNode(what));
        before.add(hook(Rt.class, "unsupported", "(Ljava/lang/String;)V"));
        m.instructions.insertBefore(call, before);
    }

    /** {@code insn} alone, as a list. */
    static InsnList just(AbstractInsnNode insn) {
        InsnList code = new InsnList();
        code.add(insn);
        return code;
    }

    /**
     * {@code enter} at the start and {@code exit} on every way out: before each return, and in a handler for everything
     * thrown. {@code needsThis}: they load {@code this}, from its slot.
     */
    static void wrap(ClassNode cn, MethodNode m, boolean needsThis, Supplier<InsnList> enter, Supplier<InsnList> exit) {
        Object[] locals = ThisSlot.inHandler(cn, m, needsThis);
        LabelNode start = new LabelNode(), end = new LabelNode(), handler = new LabelNode();
        for (AbstractInsnNode insn : m.instructions.toArray()) {
            if (insn.getOpcode() >= Opcodes.IRETURN && insn.getOpcode() <= Opcodes.RETURN) {
                m.instructions.insertBefore(insn, exit.get());
            }
        }
        InsnList first = enter.get();
        first.add(start);
        m.instructions.insert(first);
        m.instructions.add(end);
        m.instructions.add(handler);
        if ((cn.version & 0xffff) >= Opcodes.V1_6) {
            m.instructions.add(
                    new FrameNode(Opcodes.F_FULL, locals.length, locals, 1, new Object[] {"java/lang/Throwable"}));
        }
        m.instructions.add(exit.get());
        m.instructions.add(new InsnNode(Opcodes.ATHROW));
        m.tryCatchBlocks.add(new TryCatchBlockNode(start, end, handler, null));
    }
}

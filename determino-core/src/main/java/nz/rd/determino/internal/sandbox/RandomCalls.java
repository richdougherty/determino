package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Hooks.hook;

import java.util.ArrayDeque;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Generators that would seed themselves from the host, made with the run's seed instead ({@link SeedsRt}).
 */
final class RandomCalls {
    RandomCalls(RewriteContext ctx) {
    }

    /**
     * {@code Constructor.newInstance}: a generator that would seed itself from the host is made with a seed of the run's
     * ({@link SeedsRt#seeded}).
     */
    static void reflectiveRandoms(MethodNode m, MethodInsnNode call) {
        if (!call.owner.equals("java/lang/reflect/Constructor") || !call.name.equals("newInstance")) {
            return;
        }
        int args = m.maxLocals++;
        String constructor = "Ljava/lang/reflect/Constructor;";
        InsnList code = new InsnList();
        code.add(new VarInsnNode(Opcodes.ASTORE, args));
        code.add(hook(SeedsRt.class, "seeded", "(" + constructor + ")" + constructor));
        code.add(new InsnNode(Opcodes.DUP));
        code.add(new VarInsnNode(Opcodes.ALOAD, args));
        code.add(hook(SeedsRt.class, "seedArguments", "(" + constructor + "[Ljava/lang/Object;)[Ljava/lang/Object;"));
        m.instructions.insertBefore(call, code);
    }

    private static final String DSR = "nz/rd/determino/internal/jdk/DeterministicSecureRandom";

    /**
     * {@code new SecureRandom()} and {@code new SecureRandom(seed)} make a deterministic one, seeded
     * from the run's sequence (and the given seed): the NEW and its constructor call are paired by a stack, as the
     * bytecode nests them. A constructor call without a NEW is a subclass's.
     */
    void secureRandoms(MethodNode m) {
        ArrayDeque<TypeInsnNode> open = new ArrayDeque<>();
        for (AbstractInsnNode insn : m.instructions.toArray()) {
            if (insn.getOpcode() == Opcodes.NEW && ((TypeInsnNode) insn).desc.equals("java/security/SecureRandom")) {
                open.push((TypeInsnNode) insn);
            } else if (insn instanceof MethodInsnNode call
                    && call.getOpcode() == Opcodes.INVOKESPECIAL
                    && call.name.equals("<init>")
                    && call.owner.equals("java/security/SecureRandom")) {
                if (open.isEmpty()) {
                    secureRandomSuper(m, call);
                    continue;
                }
                TypeInsnNode made = open.pop();
                if (call.desc.equals("()V") || call.desc.equals("([B)V")) {
                    made.desc = DSR;
                    m.instructions.insertBefore(
                            call,
                            call.desc.equals("()V")
                                    ? hook(SeedsRt.class, "randomSeed", "()J")
                                    : hook(SeedsRt.class, "randomSeedFrom", "([B)J"));
                    call.owner = DSR;
                    call.desc = "(J)V";
                }
            }
        }
    }

    /**
     * A subclass's {@code super()} or {@code super(seed)}: to the constructor that takes what makes the bytes, given
     * the run's.
     */
    private static void secureRandomSuper(MethodNode m, MethodInsnNode call) {
        String spi = "Ljava/security/SecureRandomSpi;";
        if (call.desc.equals("()V") || call.desc.equals("([B)V")) {
            InsnList code = new InsnList();
            code.add(
                    call.desc.equals("()V")
                            ? hook(SeedsRt.class, "secureRandomSpi", "()" + spi)
                            : hook(SeedsRt.class, "secureRandomSpiFrom", "([B)" + spi));
            code.add(hook(SeedsRt.class, "secureRandomProvider", "()Ljava/security/Provider;"));
            m.instructions.insertBefore(call, code);
            call.desc = "(" + spi + "Ljava/security/Provider;)V";
        }
    }
}

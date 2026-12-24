package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.ClassFacts.isGuest;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;

/**
 * Static finals the JDK reads by their modifiers, which therefore stay final when a class's static initialiser becomes
 * the run's ({@link SiteRewriter#INIT_BODY}, which may not write a final): {@code ObjectStreamClass} ignores a
 * {@code serialPersistentFields} that isn't {@code private static final}, and a {@code serialVersionUID} that isn't
 * {@code static final}. Where the expression that initialises one is self-contained (constants, class literals, the
 * primitive types' {@code TYPE}, arrays, and objects of classes outside the program, such as
 * {@code ObjectStreamField}), it moves to a {@code <clinit>} of the JVM's own, which writes the field once per loader
 * as the JVM would have; the run's initialiser does the rest. The value then holds nothing of any run, so a reused
 * loader keeps it ({@link LoaderReset} resets only fields that aren't final). Any other such field is still made plain,
 * as before: a known gap.
 */
final class KeptStatics {
    private KeptStatics() {}

    /** The static finals whose modifiers the JDK reads. */
    static final Set<String> NAMES = Set.of("serialPersistentFields", "serialVersionUID");

    /**
     * Takes out of {@code clinit} the code that initialises each of {@code cn}'s {@link #NAMES} that is self-contained,
     * and gives it back as a {@code <clinit>} of its own (left to the JVM, unrewritten); null if there is none. The
     * names of the fields it writes go into {@code kept}.
     */
    static MethodNode split(ClassNode cn, MethodNode clinit, Set<String> kept) {
        boolean any = false;
        for (FieldNode f : cn.fields) {
            any |= (f.access & (Opcodes.ACC_STATIC | Opcodes.ACC_FINAL)) == (Opcodes.ACC_STATIC | Opcodes.ACC_FINAL)
                    && f.value == null
                    && NAMES.contains(f.name);
        }
        if (!any || !clinit.tryCatchBlocks.isEmpty()) {
            return null;
        }
        Frame<BasicValue>[] frames;
        try {
            frames = new Analyzer<>(new BasicInterpreter()).analyze(cn.name, clinit);
        } catch (AnalyzerException e) {
            return null;
        }
        AbstractInsnNode[] insns = clinit.instructions.toArray();
        List<AbstractInsnNode> moved = new ArrayList<>();
        for (int p = 0; p < insns.length; p++) {
            if (!(insns[p] instanceof FieldInsnNode put)
                    || put.getOpcode() != Opcodes.PUTSTATIC
                    || !put.owner.equals(cn.name)
                    || !NAMES.contains(put.name)
                    || frames[p] == null
                    || frames[p].getStackSize() != 1
                    || !isKeptField(cn, put.name)) {
                continue;
            }
            int s = p - 1;
            while (s >= 0 && (frames[s] == null || frames[s].getStackSize() != 0)) {
                s--;
            }
            if (s < 0 || frames[s] == null) {
                continue;
            }
            boolean self = true;
            for (int i = s; i < p && self; i++) {
                self = selfContained(insns[i]);
            }
            if (!self) {
                continue;
            }
            for (int i = s; i <= p; i++) {
                if (insns[i].getOpcode() >= 0) {
                    moved.add(insns[i]);
                }
            }
            kept.add(put.name);
        }
        if (moved.isEmpty()) {
            return null;
        }
        MethodNode own = new MethodNode(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        for (AbstractInsnNode insn : moved) {
            clinit.instructions.remove(insn);
            own.instructions.add(insn);
        }
        own.instructions.add(new InsnNode(Opcodes.RETURN));
        return own;
    }

    private static boolean isKeptField(ClassNode cn, String name) {
        for (FieldNode f : cn.fields) {
            if (f.name.equals(name)) {
                return (f.access & (Opcodes.ACC_STATIC | Opcodes.ACC_FINAL)) == (Opcodes.ACC_STATIC | Opcodes.ACC_FINAL)
                        && f.value == null;
            }
        }
        return false;
    }

    /** Whether an instruction of an initialising expression needs nothing of the run, and does nothing to it. */
    private static boolean selfContained(AbstractInsnNode insn) {
        int op = insn.getOpcode();
        if (insn instanceof LabelNode || insn instanceof LineNumberNode) {
            return true;
        }
        if (insn instanceof FrameNode) {
            return false; // A branch target: not a straight line.
        }
        if (op >= Opcodes.ACONST_NULL && op <= Opcodes.SIPUSH) {
            return true;
        }
        if (insn instanceof LdcInsnNode l) {
            return !(l.cst instanceof ConstantDynamic) && !(l.cst instanceof Handle);
        }
        if (op >= Opcodes.IASTORE && op <= Opcodes.SASTORE
                || op == Opcodes.DUP
                || op == Opcodes.NEWARRAY
                || op == Opcodes.ANEWARRAY
                || op == Opcodes.MULTIANEWARRAY) {
            return true; // An array's class (of the program's classes too) is loaded, not initialised.
        }
        if (insn instanceof TypeInsnNode t && op == Opcodes.NEW) {
            return !isGuest(t.desc);
        }
        if (insn instanceof MethodInsnNode m && op == Opcodes.INVOKESPECIAL) {
            return m.name.equals("<init>") && !isGuest(m.owner);
        }
        if (insn instanceof FieldInsnNode f && op == Opcodes.GETSTATIC) {
            return f.name.equals("TYPE") && f.owner.startsWith("java/lang/") && !isGuest(f.owner);
        }
        return false;
    }
}

package nz.rd.determino.internal.sandbox;

import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceValue;

/**
 * The objects and arrays that a method makes and itself stores where another thread may find them. C2 makes such an object with all
 * the thread's earlier stores made: none of them comes after the store of its reference, nor after any later store.
 *
 * <p>Not one that stays in the method: C2 leaves its making out, and then it holds nothing. So what isn't seen here to leave (one
 * passed to a call, returned, stored in another new object, or in {@code this} by a constructor) isn't given: the stores around it
 * may swap, though C2 may keep their order.
 */
final class NewObjects {
    private NewObjects() {}

    /** The instructions of {@code m} that make them. */
    static Set<AbstractInsnNode> stored(ClassNode cn, MethodNode m) {
        AbstractInsnNode[] insns = m.instructions.toArray();
        boolean makes = false, stores = false;
        for (AbstractInsnNode insn : insns) {
            makes |= makes(insn);
            stores |= stores(insn);
        }
        if (!makes || !stores) {
            return Set.of();
        }
        Frame<SourceValue>[] frames;
        try {
            frames = new Analyzer<>(new ReferenceSources()).analyze(cn.name, m);
        } catch (AnalyzerException | RuntimeException e) {
            return Set.of();
        }
        Map<AbstractInsnNode, Integer> index = new IdentityHashMap<>();
        for (int i = 0; i < insns.length; i++) {
            index.put(insns[i], i);
        }
        Set<AbstractInsnNode> made = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int i = 0; i < insns.length; i++) {
            Frame<SourceValue> f = frames[i];
            if (f == null || !stores(insns[i])) {
                continue;
            }
            Set<AbstractInsnNode> from = origins(top(f, 0), frames, index);
            from.removeIf(o -> !makes(o));
            if (from.isEmpty()) {
                continue;
            }
            if (insns[i].getOpcode() != Opcodes.PUTSTATIC) {
                SourceValue into = top(f, insns[i].getOpcode() == Opcodes.PUTFIELD ? 1 : 2);
                Set<AbstractInsnNode> holders = origins(into, frames, index);
                boolean constructor = m.name.equals("<init>");
                if (holders.stream().allMatch(o -> makes(o) || constructor && isThis(o))) {
                    continue; // Not where it may also be another object: that one may be shared.
                }
            }
            made.addAll(from);
        }
        return made;
    }

    private static boolean makes(AbstractInsnNode insn) {
        return switch (insn.getOpcode()) {
            case Opcodes.NEW, Opcodes.NEWARRAY, Opcodes.ANEWARRAY, Opcodes.MULTIANEWARRAY -> true;
            default -> false;
        };
    }

    private static boolean stores(AbstractInsnNode insn) {
        return insn.getOpcode() == Opcodes.PUTFIELD || insn.getOpcode() == Opcodes.PUTSTATIC || insn.getOpcode() == Opcodes.AASTORE;
    }

    private static boolean isThis(AbstractInsnNode insn) {
        return insn instanceof ReferenceSources.Given p && p.slot == 0;
    }

    private static SourceValue top(Frame<SourceValue> f, int down) {
        return f.getStack(f.getStackSize() - 1 - down);
    }

    /** The instructions {@code v} was made or loaded by, or the parameters it came in as, back through locals and copies. */
    private static Set<AbstractInsnNode> origins(SourceValue v, Frame<SourceValue>[] frames, Map<AbstractInsnNode, Integer> index) {
        Set<AbstractInsnNode> found = Collections.newSetFromMap(new IdentityHashMap<>());
        origins(v, frames, index, found, new HashSet<>());
        return found;
    }

    private static void origins(
            SourceValue v,
            Frame<SourceValue>[] frames,
            Map<AbstractInsnNode, Integer> index,
            Set<AbstractInsnNode> found,
            Set<AbstractInsnNode> seen) {
        if (ReferenceSources.untracked(v)) {
            return;
        }
        for (AbstractInsnNode p : v.insns) {
            if (!seen.add(p)) {
                continue;
            }
            if (p instanceof ReferenceSources.Given) {
                found.add(p);
                continue;
            }
            Frame<SourceValue> f = frames[index.get(p)];
            switch (p.getOpcode()) {
                case Opcodes.ALOAD -> origins(f.getLocal(((VarInsnNode) p).var), frames, index, found, seen);
                case Opcodes.ASTORE, Opcodes.DUP, Opcodes.DUP_X1, Opcodes.DUP_X2, Opcodes.CHECKCAST ->
                    origins(top(f, 0), frames, index, found, seen);
                default -> found.add(p);
            }
        }
    }
}

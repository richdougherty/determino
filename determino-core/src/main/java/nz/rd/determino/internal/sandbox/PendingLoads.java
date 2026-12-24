package nz.rd.determino.internal.sandbox;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Where a plain field load may be left pending ({@code Sandbox.pendingLoads}): the load is split into its issue, where
 * it is, and its resolve, where the loaded value is first needed. Found on the method's code as written, before any
 * rewriting, and on straight-line code only:
 *
 * <ul>
 *   <li>The load is a plain field load ({@code plain}) whose value goes at once to a local ({@code int r = s.x;}).
 *       A value used straight from the stack is used at once, so nothing is gained.
 *   <li>Its window runs on to the first instruction that uses or overwrites the local, or that a pending load may not
 *       pass: a branch, a switch, a return or throw, a jump target (a join), a call, a monitor, an array access, an
 *       allocation, a type check, an instruction that may throw on its own (a division), any field access that isn't
 *       plain, and any access to a field of the same name (which may be the same location). The resolve goes just
 *       before that instruction.
 *   <li>A window must hold at least one store (a plain field store), or there is nothing for the load to pass.
 *   <li>No part of a window may be inside an exception handler's range: a handler is a join the window can't see. An
 *       exception thrown in a window (a null receiver of a store) leaves the method with the value unused; the machine
 *       drops that pending load.
 *   <li>Constructors and static initialisers are left alone.
 * </ul>
 *
 * Everything else (local loads and stores of other locals, constants, arithmetic, stack shuffles, plain field loads of
 * other names) may be in a window. Conservative by design: every stop is a place where the pending load is read, as an
 * ordinary read, so a stop too many costs only reach, never soundness.
 */
final class PendingLoads {
    private PendingLoads() {}

    /** A load ({@code load}, then {@code store} to its local), to be resolved just before {@code resolveBefore}. */
    record Window(FieldInsnNode load, VarInsnNode store, AbstractInsnNode resolveBefore) {}

    /** The windows of {@code m}'s loads, in code order; {@code plain} says whether a field access is a plain one. */
    static List<Window> windows(MethodNode m, Predicate<FieldInsnNode> plain) {
        List<Window> out = new ArrayList<>();
        if (m.name.equals("<init>") || m.name.equals("<clinit>") || m.instructions.size() == 0) {
            return out;
        }
        Set<LabelNode> targets = new HashSet<>();
        for (AbstractInsnNode insn : m.instructions) {
            if (insn instanceof JumpInsnNode j) {
                targets.add(j.label);
            } else if (insn instanceof TableSwitchInsnNode t) {
                targets.add(t.dflt);
                targets.addAll(t.labels);
            } else if (insn instanceof LookupSwitchInsnNode l) {
                targets.add(l.dflt);
                targets.addAll(l.labels);
            }
        }
        AbstractInsnNode[] insns = m.instructions.toArray();
        Map<AbstractInsnNode, Integer> index = new IdentityHashMap<>();
        for (int i = 0; i < insns.length; i++) {
            index.put(insns[i], i);
        }
        boolean[] guarded = new boolean[insns.length];
        if (m.tryCatchBlocks != null) {
            for (TryCatchBlockNode t : m.tryCatchBlocks) {
                targets.add(t.handler);
                targets.add(t.start);
                targets.add(t.end);
                for (int i = index.get(t.start); i < index.get(t.end); i++) {
                    guarded[i] = true;
                }
            }
        }
        for (int i = 0; i + 1 < insns.length; i++) {
            if (!(insns[i] instanceof FieldInsnNode f)
                    || f.getOpcode() != Opcodes.GETFIELD && f.getOpcode() != Opcodes.GETSTATIC
                    || guarded[i]
                    || !plain.test(f)) {
                continue;
            }
            Type type = Type.getType(f.desc);
            if (!(insns[i + 1] instanceof VarInsnNode store) || store.getOpcode() != type.getOpcode(Opcodes.ISTORE)) {
                continue;
            }
            int slot = store.var, size = type.getSize();
            int stores = 0;
            int j = i + 2;
            for (; j < insns.length; j++) {
                AbstractInsnNode a = insns[j];
                if (guarded[j]) {
                    break;
                }
                if (a instanceof LabelNode l) {
                    if (targets.contains(l)) {
                        break;
                    }
                    continue;
                }
                if (a instanceof LineNumberNode || a instanceof FrameNode) {
                    continue;
                }
                if (a instanceof VarInsnNode v) {
                    if (v.getOpcode() == Opcodes.RET || overlaps(v.var, width(v.getOpcode()), slot, size)) {
                        break; // A use, or the local overwritten.
                    }
                    continue;
                }
                if (a instanceof IincInsnNode inc) {
                    if (overlaps(inc.var, 1, slot, size)) {
                        break;
                    }
                    continue;
                }
                if (a instanceof FieldInsnNode g) {
                    if (g.name.equals(f.name) || !plain.test(g)) {
                        break; // May be the same location, or not plain (a barrier).
                    }
                    if (g.getOpcode() == Opcodes.PUTFIELD || g.getOpcode() == Opcodes.PUTSTATIC) {
                        stores++;
                    }
                    continue;
                }
                if (a instanceof LdcInsnNode ldc && (ldc.cst instanceof Number || ldc.cst instanceof String)) {
                    continue;
                }
                if (a instanceof IntInsnNode n && n.getOpcode() != Opcodes.NEWARRAY) {
                    continue;
                }
                if (a instanceof InsnNode && passable(a.getOpcode())) {
                    continue;
                }
                break;
            }
            if (stores > 0 && j < insns.length) {
                out.add(new Window(f, store, insns[j]));
            }
        }
        return out;
    }

    /** Slots a local load or store of this opcode covers. */
    private static int width(int op) {
        return op == Opcodes.LLOAD || op == Opcodes.DLOAD || op == Opcodes.LSTORE || op == Opcodes.DSTORE ? 2 : 1;
    }

    private static boolean overlaps(int a, int aSize, int b, int bSize) {
        return a < b + bSize && b < a + aSize;
    }

    /** A no-operand instruction a pending load may pass: constants, arithmetic that can't throw, conversions, compares, stack shuffles. */
    private static boolean passable(int op) {
        if (op == Opcodes.NOP || op >= Opcodes.ACONST_NULL && op <= Opcodes.DCONST_1) {
            return true;
        }
        if (op >= Opcodes.POP && op <= Opcodes.SWAP) {
            return true;
        }
        if (op >= Opcodes.IADD && op <= Opcodes.LXOR) {
            return op != Opcodes.IDIV && op != Opcodes.LDIV && op != Opcodes.IREM && op != Opcodes.LREM;
        }
        return op >= Opcodes.I2L && op <= Opcodes.DCMPG;
    }
}

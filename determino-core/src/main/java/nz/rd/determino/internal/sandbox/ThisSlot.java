package nz.rd.determino.internal.sandbox;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Where a method has {@code this}, for a handler that goes around all of it: what the handler's frame says is in slot 0
 * must be there wherever the method may throw. Code from javac always has it there. Other compilers' may not: one may put
 * something else in the slot (Clojure's clears it, so as not to hold on to a sequence's head), and ASM, which works out
 * the frames for most of them, gives code that nothing reaches a frame without locals.
 */
final class ThisSlot {
    private ThisSlot() {}

    /**
     * The locals of a handler around all of {@code m}: {@code this}, or none, for a static method and for one that puts
     * something else in its slot, unless {@code needed}. Then the method's own code is changed to use another slot, and
     * {@code this} stays where it was. (Only then: what the method lets go of, the collector may take.)
     */
    static Object[] inHandler(ClassNode cn, MethodNode m, boolean needed) {
        if ((m.access & Opcodes.ACC_STATIC) != 0) {
            return new Object[0];
        }
        int other = 0;
        if (overwritten(m)) {
            if (!needed) {
                return new Object[0];
            }
            other = m.maxLocals;
            m.maxLocals += 2; // A long or a double may be put there.
            for (AbstractInsnNode insn : m.instructions) {
                if (insn instanceof VarInsnNode v && v.var == 0) {
                    v.var = other;
                } else if (insn instanceof IincInsnNode i && i.var == 0) {
                    i.var = other;
                }
            }
            InsnList copy = new InsnList();
            copy.add(new VarInsnNode(Opcodes.ALOAD, 0));
            copy.add(new VarInsnNode(Opcodes.ASTORE, other));
            m.instructions.insert(copy);
        }
        Map<FrameNode, List<Object>> frames = locals(cn, m);
        boolean everywhere = other == 0;
        for (List<Object> locals : frames.values()) {
            everywhere &= !locals.isEmpty() && hasThis(cn, locals.get(0));
        }
        if (!everywhere) {
            // Nothing is put in slot 0, so it has `this` wherever the method gets to; a frame that doesn't say so is of
            // code it never gets to.
            int moved = other;
            frames.forEach((frame, locals) -> {
                Object first = locals.isEmpty() ? Opcodes.TOP : locals.remove(0);
                boolean wide = first == Opcodes.LONG || first == Opcodes.DOUBLE;
                locals.add(0, first == Opcodes.UNINITIALIZED_THIS ? first : cn.name);
                if (wide) {
                    locals.add(1, Opcodes.TOP);
                }
                if (moved != 0 && first != Opcodes.TOP) {
                    for (int size = size(locals); size < moved; size++) {
                        locals.add(Opcodes.TOP);
                    }
                    locals.add(first);
                }
                inFull(frame, locals);
            });
        }
        return new Object[] {cn.name};
    }

    private static boolean overwritten(MethodNode m) {
        for (AbstractInsnNode insn : m.instructions) {
            if (insn instanceof VarInsnNode v
                    && v.var == 0
                    && v.getOpcode() >= Opcodes.ISTORE
                    && v.getOpcode() <= Opcodes.ASTORE) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasThis(ClassNode cn, Object local) {
        return local == Opcodes.UNINITIALIZED_THIS || cn.name.equals(local);
    }

    /** How many slots these take. */
    private static int size(List<Object> locals) {
        int size = 0;
        for (Object l : locals) {
            size += l == Opcodes.LONG || l == Opcodes.DOUBLE ? 2 : 1;
        }
        return size;
    }

    /** Makes {@code frame} say all its locals, {@code locals}, not what changed. */
    static void inFull(FrameNode frame, List<Object> locals) {
        frame.type = frame.type == Opcodes.F_NEW ? Opcodes.F_NEW : Opcodes.F_FULL;
        frame.local = locals;
        frame.stack = frame.stack == null ? List.of() : frame.stack;
    }

    /** Each frame's locals in full: a class file has most as what changed since the frame before. */
    static Map<FrameNode, List<Object>> locals(ClassNode cn, MethodNode m) {
        List<Object> now = new ArrayList<>();
        if ((m.access & Opcodes.ACC_STATIC) == 0) {
            now.add(m.name.equals("<init>") ? Opcodes.UNINITIALIZED_THIS : cn.name);
        }
        for (Type t : Type.getArgumentTypes(m.desc)) {
            now.add(
                    switch (t.getSort()) {
                        case Type.LONG -> Opcodes.LONG;
                        case Type.DOUBLE -> Opcodes.DOUBLE;
                        case Type.FLOAT -> Opcodes.FLOAT;
                        case Type.ARRAY, Type.OBJECT -> t.getInternalName();
                        default -> Opcodes.INTEGER;
                    });
        }
        Map<FrameNode, List<Object>> out = new IdentityHashMap<>();
        for (AbstractInsnNode insn : m.instructions) {
            if (insn instanceof FrameNode f) {
                switch (f.type) {
                    case Opcodes.F_NEW, Opcodes.F_FULL -> now = f.local == null ? List.of() : f.local;
                    case Opcodes.F_APPEND -> {
                        now = new ArrayList<>(now);
                        now.addAll(f.local);
                    }
                    case Opcodes.F_CHOP -> now = now.subList(0, now.size() - f.local.size());
                    default -> {} // The same as before.
                }
                out.put(f, new ArrayList<>(now));
            }
        }
        return out;
    }
}

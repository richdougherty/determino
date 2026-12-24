package nz.rd.determino.internal.sandbox;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * An instruction's operands, taken off the stack into new locals of the method, so that code can use one that lies under
 * others: {@link #take} writes the stores, {@link #back} the loads that put them all back as they were.
 */
final class Operands {
    private final Type[] types;
    private final int from;
    private final int[] locals;

    private Operands(Type[] types, int from) {
        this.types = types;
        this.from = from;
        this.locals = new int[types.length];
    }

    /** The operands from the {@code from}th on ({@code types}, the deepest first): what takes them goes at {@code code}'s end. */
    static Operands take(MethodNode m, Type[] types, int from, InsnList code) {
        Operands o = new Operands(types, from);
        for (int i = types.length - 1; i >= from; i--) {
            o.locals[i] = m.maxLocals;
            m.maxLocals += types[i].getSize();
            code.add(new VarInsnNode(types[i].getOpcode(Opcodes.ISTORE), o.locals[i]));
        }
        return o;
    }

    /** One that was taken. */
    VarInsnNode load(int i) {
        return new VarInsnNode(types[i].getOpcode(Opcodes.ILOAD), locals[i]);
    }

    /** All that were taken, on the stack again. */
    void back(InsnList code) {
        for (int i = from; i < types.length; i++) {
            code.add(load(i));
        }
    }
}

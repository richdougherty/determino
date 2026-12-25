package nz.rd.determino.interp.jit;

import nz.rd.determino.interp.jit.AccessCode.Mode;

/**
 * One access of a long or a double by a bytecode, as much of it as decides how many accesses of memory it is: a
 * field's or an array element's, which of the two types, the mode, and whether it stores a constant.
 *
 * <p>{@code constant}: the value stored was pushed by the instruction just before (lconst, dconst, ldc2_w). That is
 * the least a compiler knows to be constant; C1 folds more than this, so some stores it makes as constants are
 * taken here as stores of a register pair.
 */
public record Wide(Where where, Type type, Mode mode, boolean constant) {
    public enum Where { FIELD, ELEMENT }

    public enum Type { LONG, DOUBLE }

    /** How the access reaches memory: at once, or as its two 32-bit words in an order. */
    public enum Words {
        WHOLE, LOW_THEN_HIGH, HIGH_THEN_LOW,
        /** Two words in no defined order: which goes first is a choice of the run, made at each access. */
        EITHER_ORDER
    }
}

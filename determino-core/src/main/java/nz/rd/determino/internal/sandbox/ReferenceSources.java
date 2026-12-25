package nz.rd.determino.internal.sandbox;

import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

/**
 * {@link SourceInterpreter} for the references only: what {@link DependencySites} traces (receivers and reference
 * arguments, through ALOAD, ASTORE, DUP and CHECKCAST). A primitive value is one shared value of its size,
 * {@link #untracked}, whose only source is {@link #UNTRACKED}, not an instruction; so a join of primitives is the same
 * value, with no set made or compared. Each reference is as {@link SourceInterpreter} gives it, but that a parameter has a
 * source of its own ({@link Given}), as a caught exception has.
 *
 * <p>A trace that meets {@link #UNTRACKED} gives up, as it does at the primitive's own instruction (an ISTORE, an
 * IADD) under {@link SourceInterpreter}; so a slot that is a primitive on one path and a reference on another traces
 * as it did. The trace's result is the same; the analysis is cheaper (most slots of most methods are primitives).
 *
 * <p>Joined values keep their sources as bits ({@link Joined}), not in a hash set made anew at each join: an interpreter's
 * loop of thousands of instructions joins some hundred thousand times, and took seconds, without a step of the run.
 */
class ReferenceSources extends SourceInterpreter {
    /** The source of every primitive value: no instruction of any method. */
    static final AbstractInsnNode UNTRACKED = new InsnNode(Opcodes.NOP);

    private static final SourceValue ONE = new SourceValue(1, Set.of(UNTRACKED));
    private static final SourceValue TWO = new SourceValue(2, Set.of(UNTRACKED));

    ReferenceSources() {
        super(Opcodes.ASM9);
    }

    /** Whether {@code v} is a primitive's: its sources aren't kept. */
    static boolean untracked(SourceValue v) {
        return v.insns.contains(UNTRACKED);
    }

    /** The source of what a method is given, by no instruction of its own: a reference parameter ({@code this} too), or a caught exception. */
    static final class Given extends LabelNode {
        /** The parameter's local slot; -1 for an exception. */
        final int slot;

        private Given(int slot) {
            this.slot = slot;
        }
    }

    private final Map<Integer, Given> given = new HashMap<>();

    /**
     * A reference parameter's own source. {@link SourceInterpreter} gives it none, and then a join with a value stored to its
     * local ({@code while (n.next != null) n = n.next;}) would have only that one's, as if it never held the parameter.
     */
    @Override
    public SourceValue newParameterValue(boolean isInstanceMethod, int local, Type type) {
        return type.getSort() < Type.ARRAY
                ? newValue(type)
                : new SourceValue(1, Set.of(given.computeIfAbsent(local, Given::new)));
    }

    @Override
    public SourceValue newExceptionValue(TryCatchBlockNode block, Frame<SourceValue> handler, Type type) {
        return new SourceValue(1, Set.of(given.computeIfAbsent(-1, Given::new)));
    }

    private static SourceValue untracked(int size) {
        return size == 2 ? TWO : ONE;
    }

    private static boolean isReference(String desc) {
        char c = desc.charAt(0);
        return c == 'L' || c == '[';
    }

    @Override
    public SourceValue newValue(Type type) {
        return type != null && type.getSort() < Type.ARRAY && type.getSort() != Type.VOID
                ? untracked(type.getSize())
                : super.newValue(type);
    }

    @Override
    public SourceValue newOperation(AbstractInsnNode insn) {
        SourceValue v = super.newOperation(insn);
        boolean reference =
                switch (insn.getOpcode()) {
                    case Opcodes.ACONST_NULL, Opcodes.NEW, Opcodes.JSR -> true;
                    case Opcodes.LDC -> !(((LdcInsnNode) insn).cst instanceof Number);
                    case Opcodes.GETSTATIC -> isReference(((FieldInsnNode) insn).desc);
                    default -> false;
                };
        return reference ? v : untracked(v.getSize());
    }

    @Override
    public SourceValue copyOperation(AbstractInsnNode insn, SourceValue value) {
        return switch (insn.getOpcode()) {
            case Opcodes.ALOAD, Opcodes.ASTORE -> super.copyOperation(insn, value);
            case Opcodes.ILOAD,
                    Opcodes.LLOAD,
                    Opcodes.FLOAD,
                    Opcodes.DLOAD,
                    Opcodes.ISTORE,
                    Opcodes.LSTORE,
                    Opcodes.FSTORE,
                    Opcodes.DSTORE -> untracked(value.getSize());
                // DUP and the other stack copies: a copy of a primitive is one.
            default -> untracked(value) ? untracked(value.getSize()) : super.copyOperation(insn, value);
        };
    }

    @Override
    public SourceValue unaryOperation(AbstractInsnNode insn, SourceValue value) {
        SourceValue v = super.unaryOperation(insn, value);
        boolean reference =
                switch (insn.getOpcode()) {
                    case Opcodes.NEWARRAY, Opcodes.ANEWARRAY, Opcodes.CHECKCAST -> true;
                    case Opcodes.GETFIELD -> isReference(((FieldInsnNode) insn).desc);
                    default -> false; // A primitive, or no value (a branch, a return, a store).
                };
        return reference ? v : untracked(v.getSize());
    }

    @Override
    public SourceValue binaryOperation(AbstractInsnNode insn, SourceValue value1, SourceValue value2) {
        SourceValue v = super.binaryOperation(insn, value1, value2);
        return insn.getOpcode() == Opcodes.AALOAD ? v : untracked(v.getSize());
    }

    @Override
    public SourceValue naryOperation(AbstractInsnNode insn, List<? extends SourceValue> values) {
        SourceValue v = super.naryOperation(insn, values);
        String desc = insn instanceof MethodInsnNode call
                ? call.desc
                : insn instanceof InvokeDynamicInsnNode indy ? indy.desc : null;
        if (desc == null) {
            return v; // MULTIANEWARRAY.
        }
        Type result = Type.getReturnType(desc);
        return result.getSort() < Type.ARRAY && result.getSort() != Type.VOID ? untracked(v.getSize()) : v;
    }

    @Override
    public SourceValue merge(SourceValue value1, SourceValue value2) {
        if (value1 == value2) {
            return value1;
        }
        if ((++joins & BUSY_EVERY) == 0) {
            busy();
        }
        if (value1.insns instanceof Joined j && value2.size == value1.size && value2.insns.size() == 1) {
            if (j.contains(value2.insns.iterator().next())) {
                return value1; // Most joins.
            }
        }
        long[] all = value1.insns instanceof Joined j ? j.bits : bits(value1.insns);
        long[] more = value2.insns instanceof Joined j ? j.bits : bits(value2.insns);
        boolean within = more.length <= all.length;
        for (int i = 0; within && i < more.length; i++) {
            within = (more[i] & ~all[i]) == 0;
        }
        if (within && value1.size == value2.size) {
            return value1;
        }
        long[] union = Arrays.copyOf(all, Math.max(all.length, more.length));
        for (int i = 0; i < more.length; i++) {
            union[i] |= more[i];
        }
        return new SourceValue(Math.min(value1.size, value2.size), new Joined(union));
    }

    private static final int BUSY_EVERY = (1 << 14) - 1;

    private int joins;

    /**
     * Tells the run that loads the class that is rewritten, if one does, that there is progress though no step is taken: the
     * host ends a run that takes none for seconds as one that hangs.
     */
    static void busy() {
        Ctx c = Engine.current();
        if (c != null) {
            c.engine().busy();
        }
    }

    /** The sources met in a join, each at its number. */
    private final List<AbstractInsnNode> sources = new ArrayList<>();

    private final Map<AbstractInsnNode, Integer> numbers = new IdentityHashMap<>();

    private long[] bits(Set<AbstractInsnNode> insns) {
        long[] bits = {};
        for (AbstractInsnNode insn : insns) {
            Integer number = numbers.get(insn);
            if (number == null) {
                numbers.put(insn, number = sources.size());
                sources.add(insn);
            }
            if (number >> 6 >= bits.length) {
                bits = Arrays.copyOf(bits, (number >> 6) + 1);
            }
            bits[number >> 6] |= 1L << number;
        }
        return bits;
    }

    /** What a joined value may come from: bit {@code n} is the source numbered {@code n}. Never changed. */
    private final class Joined extends AbstractSet<AbstractInsnNode> {
        /** Its last word isn't 0. */
        final long[] bits;

        private final int size;

        Joined(long[] bits) {
            this.bits = bits;
            int n = 0;
            for (long word : bits) {
                n += Long.bitCount(word);
            }
            size = n;
        }

        @Override
        public int size() {
            return size;
        }

        @Override
        public boolean contains(Object o) {
            Integer number = numbers.get(o);
            return number != null && number >> 6 < bits.length && (bits[number >> 6] & 1L << number) != 0;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Joined j ? Arrays.equals(bits, j.bits) : super.equals(o);
        }

        @Override
        public int hashCode() {
            return super.hashCode(); // As any set of them.
        }

        @Override
        public Iterator<AbstractInsnNode> iterator() {
            return new Iterator<>() {
                private int word;
                private long left = bits.length == 0 ? 0 : bits[0];

                @Override
                public boolean hasNext() {
                    while (left == 0 && word < bits.length - 1) {
                        left = bits[++word];
                    }
                    return left != 0;
                }

                @Override
                public AbstractInsnNode next() {
                    if (!hasNext()) {
                        throw new NoSuchElementException();
                    }
                    int bit = Long.numberOfTrailingZeros(left);
                    left &= left - 1;
                    return sources.get((word << 6) + bit);
                }
            };
        }
    }
}

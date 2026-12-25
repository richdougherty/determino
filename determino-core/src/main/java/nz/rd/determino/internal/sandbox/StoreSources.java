package nz.rd.determino.internal.sandbox;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Interpreter;
import org.objectweb.asm.tree.analysis.Value;

/**
 * The sources of each store of a method, found once in its bytecode (the static half of {@link WriteDependencies}): for a field store, the field loads its
 * value was computed from; and the field loads that are <em>contained</em>, whose value goes nowhere but into the
 * values of such stores. Also, for each load of an array's element, the loads its index was computed from.
 *
 * <p>This is what a memory model needs to order a write after only the reads it depends on (ARM makes a store
 * visible before an earlier load it doesn't depend on; a promise is kept only by a write that doesn't derive from
 * it). A load that is not contained is taken to decide everything its thread does afterwards: its value reached a
 * branch, a call, a return, an array index, a receiver, something that may throw. That is the strong side: it
 * orders more than the hardware does, never less. The result is static, so it is the same in every run.
 */
final class StoreSources {
    /**
     * For each PUTFIELD and PUTSTATIC reached, the GETFIELDs and GETSTATICs its value came from. Identity maps and
     * sets, in no defined order (nor is {@link #constants}): a reader puts them in code order before anything it
     * writes follows them ({@link DependencySites#record}).
     */
    final Map<AbstractInsnNode, Set<AbstractInsnNode>> stores = new IdentityHashMap<>();
    /**
     * For each load of an array's element, the loads its index was computed from, of fields and of elements that are
     * whole numbers: an address dependency, which no CPU and no compiler goes against ({@link AddressDependencies}).
     * An index that came in as a parameter, or from a call other than arithmetic, isn't followed.
     */
    final Map<AbstractInsnNode, Set<AbstractInsnNode>> indexes = new IdentityHashMap<>();
    /** The loads whose value went somewhere other than a store's value. */
    final Set<AbstractInsnNode> escaped = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    /**
     * For each store whose value is a constant wherever it is reached from, or one of a few: those constants (boxed
     * primitives). Arithmetic on constants is folded, and a value that is one constant on one path and another on
     * another is either ({@code v++} in a local, {@code c ? 1 : 2}), up to {@link #MAX_CONSTANTS}. A constant that only a
     * {@code VarHandle} stores isn't here, so load buffering of it isn't found.
     */
    final Map<AbstractInsnNode, Set<Object>> constants = new IdentityHashMap<>();
    /** How many constants a value may be one of before it is taken as any value. */
    static final int MAX_CONSTANTS = 8;

    private final Set<AbstractInsnNode> notConstant = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    /**
     * Whether the method stores a field whose constants are recorded ({@link #as}: an int-like or long field). If not,
     * no constant is followed: the constants found are read only for such stores, and folding them changes no value's
     * loads. It saves most of the analysis in a loop, which is otherwise gone over again as a constant local grows by
     * one value a pass until it is {@link #MAX_CONSTANTS}.
     */
    private boolean constantsWanted;

    /** How many instructions the analysis interpreted, revisits included: for tests of its cost. */
    int interpreted;

    /** False if the method couldn't be analysed: then nothing is contained and no store's dependencies are known. */
    final boolean analysed;

    private static final Object MANY = new Object();

    /** The loads a value derives from, and the constants it may be (a {@code Set}; MANY: not known to be one of a few). */
    private record Derived(int size, Set<AbstractInsnNode> loads, Object constant) implements Value {
        @Override
        public int getSize() {
            return size;
        }

        /** As a record's, but the same value first: the analyzer compares every slot at every merge. */
        @Override
        public boolean equals(Object o) {
            return this == o
                    || o instanceof Derived d
                            && d.size == size
                            && d.loads.equals(loads)
                            && java.util.Objects.equals(d.constant, constant);
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(size, loads, constant);
        }
    }

    private static final Derived ONE = new Derived(1, Set.of(), MANY), TWO = new Derived(2, Set.of(), MANY);

    private static Derived plain(int size) {
        return size == 2 ? TWO : ONE;
    }

    StoreSources(ClassNode cn, MethodNode m) {
        if (!touchesFields(m)) {
            // No load to contain or to have made an index, no field store to source: the analysis would find nothing.
            analysed = true;
            return;
        }
        constantsWanted = storesConstants(m);
        boolean ok = true;
        try {
            new Analyzer<>(new Flow()).analyze(cn.name, m);
        } catch (AnalyzerException | RuntimeException e) {
            ok = false;
        }
        analysed = ok;
        constants.keySet().removeAll(notConstant);
    }

    /** Whether {@code m} stores a field whose constants {@link #as} keeps. */
    static boolean storesConstants(MethodNode m) {
        for (AbstractInsnNode i = m.instructions.getFirst(); i != null; i = i.getNext()) {
            int op = i.getOpcode();
            if ((op == Opcodes.PUTFIELD || op == Opcodes.PUTSTATIC) && as(0, ((FieldInsnNode) i).desc) != null) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code m} loads or stores a field, or loads a whole number from an array: what this analysis has anything to say about. */
    static boolean touchesFields(MethodNode m) {
        for (AbstractInsnNode i = m.instructions.getFirst(); i != null; i = i.getNext()) {
            int op = i.getOpcode();
            if (op == Opcodes.GETFIELD
                    || op == Opcodes.GETSTATIC
                    || op == Opcodes.PUTFIELD
                    || op == Opcodes.PUTSTATIC
                    || mayBeIndex(op)
                    || isAccess(i)) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code op} loads an array's element that an index can be computed from. */
    private static boolean mayBeIndex(int op) {
        return switch (op) {
            case Opcodes.IALOAD, Opcodes.LALOAD, Opcodes.BALOAD, Opcodes.CALOAD, Opcodes.SALOAD -> true;
            default -> false;
        };
    }

    /**
     * A call that reads a whole number through a {@code VarHandle}, {@code Unsafe} or one of the JDK's atomics: an index can be computed from
     * it, as from a field's load. Every later write is after it, as after an element's.
     */
    static boolean isAccess(AbstractInsnNode insn) {
        if (!(insn instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKEVIRTUAL) {
            return false;
        }
        int result = Type.getReturnType(call.desc).getSort();
        return result >= Type.BOOLEAN
                && result <= Type.LONG
                && result != Type.FLOAT
                && (call.owner.equals("java/lang/invoke/VarHandle")
                        || call.owner.startsWith(ATOMICS)
                        || isUnsafe(call));
    }

    /** An access through {@code Unsafe}, which has no site of its own ({@link AddressDependencies#UNSITED}). */
    static boolean isUnsafe(AbstractInsnNode insn) {
        return insn instanceof MethodInsnNode call
                && (call.owner.equals("sun/misc/Unsafe") || call.owner.equals(AtomicCalls.INTERNAL_UNSAFE))
                && call.desc.startsWith("(Ljava/lang/Object;J");
    }

    private static final String ATOMICS = "java/util/concurrent/atomic/Atomic";

    /**
     * Which of the {@code values} of a call ({@code this} first) is the index of the array's element that it accesses: through a
     * {@code VarHandle} or {@code Unsafe} (an offset, then), or in one of the JDK's atomic arrays. -1 for none.
     */
    private static int indexOf(AbstractInsnNode insn) {
        if (!(insn instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKEVIRTUAL) {
            return -1;
        }
        if (call.owner.startsWith(ATOMICS)) {
            return call.owner.endsWith("Array") && call.desc.startsWith("(I") ? 1 : -1;
        }
        if (isUnsafe(call)) {
            return 2;
        }
        if (!call.owner.equals("java/lang/invoke/VarHandle")) {
            return -1;
        }
        Type[] args = Type.getArgumentTypes(call.desc);
        // Of a field of an int, a value to set is there too: it is no index, and one more load to be after orders nothing.
        return args.length > 1 && args[1].getSort() == Type.INT && args[0].getSort() >= Type.ARRAY ? 2 : -1;
    }

    private void indexed(AbstractInsnNode insn, Derived index) {
        if (!index.loads().isEmpty()) {
            indexes.computeIfAbsent(insn, k -> java.util.Collections.newSetFromMap(new IdentityHashMap<>()))
                    .addAll(index.loads());
        }
    }

    /** An element's load: its array and index go into an address, and its value may go into another's. */
    private Derived element(AbstractInsnNode insn, int size, Derived array, Derived index) {
        escape(array, index);
        indexed(insn, index);
        return mayBeIndex(insn.getOpcode()) ? new Derived(size, Set.of(insn), MANY) : plain(size);
    }

    /** A call that only computes: its result is made of its arguments. */
    private static boolean computes(AbstractInsnNode insn) {
        return insn instanceof MethodInsnNode call
                && call.getOpcode() == Opcodes.INVOKESTATIC
                && (call.owner.equals("java/lang/Math")
                        || call.owner.equals("java/lang/Integer")
                        || call.owner.equals("java/lang/Long"));
    }

    private void escape(Value... values) {
        for (Value v : values) {
            escaped.addAll(((Derived) v).loads());
        }
    }

    private void store(AbstractInsnNode insn, Derived value) {
        Set<AbstractInsnNode> from =
                stores.computeIfAbsent(insn, k -> java.util.Collections.newSetFromMap(new IdentityHashMap<>()));
        for (AbstractInsnNode load : value.loads()) {
            if (load instanceof FieldInsnNode) { // An element's load is never contained: every later write is after it.
                from.add(load);
            }
        }
        Set<Object> c = constants(value);
        Set<Object> all = c == null ? null : constants.containsKey(insn) ? joined(constants.get(insn), c) : c;
        if (all == null) {
            notConstant.add(insn);
        } else {
            constants.put(insn, all);
        }
    }

    /** The constants a value may be, or null if it isn't known to be one of a few. */
    @SuppressWarnings("unchecked")
    private static Set<Object> constants(Derived value) {
        return value != null && value.loads().isEmpty() && value.constant() instanceof Set<?> c
                ? (Set<Object>) c
                : null;
    }

    /**
     * Either of two sets of constants, or null if that is too many. Counted before it is built: a constant local in a
     * loop grows by one at each pass over it until it is too many, and this is the analysis's busiest join.
     */
    private static Set<Object> joined(Set<Object> a, Set<Object> b) {
        int extra = 0;
        for (Object o : b) {
            if (!a.contains(o)) {
                extra++;
            }
        }
        if (extra == 0) {
            return a;
        }
        if (a.size() + extra > MAX_CONSTANTS) {
            return null;
        }
        Object[] all = new Object[a.size() + extra];
        int i = 0;
        for (Object o : a) {
            all[i++] = o;
        }
        for (Object o : b) {
            if (!a.contains(o)) {
                all[i++] = o;
            }
        }
        return Set.of(all);
    }

    private static Derived constant(int size, Object value) {
        return new Derived(size, Set.of(), Set.of(value));
    }

    /** {@code op} on each of {@code a}'s constants (and {@code b}'s): a folded constant expression, or null. */
    private static Derived fold(int size, Derived a, Derived b, java.util.function.BinaryOperator<Object> op) {
        Set<Object> x = constants(a);
        Set<Object> y = b == null ? Set.of(0) : constants(b);
        if (x == null || y == null) {
            return null;
        }
        java.util.LinkedHashSet<Object> out = new java.util.LinkedHashSet<>();
        for (Object i : x) {
            for (Object j : y) {
                Object r;
                try {
                    r = op.apply(i, j);
                } catch (ArithmeticException | ClassCastException e) {
                    return null;
                }
                if (r == null) {
                    return null;
                }
                out.add(r);
                if (out.size() > MAX_CONSTANTS) {
                    return null;
                }
            }
        }
        return new Derived(size, Set.of(), Set.copyOf(out));
    }

    /** An integer or long operation on two folded constants; null for anything else. */
    private static Object arithmetic(int opcode, Object a, Object b) {
        if (a instanceof Integer i && b instanceof Integer j) {
            return switch (opcode) {
                case Opcodes.IADD -> i + j;
                case Opcodes.ISUB -> i - j;
                case Opcodes.IMUL -> i * j;
                case Opcodes.IAND -> i & j;
                case Opcodes.IOR -> i | j;
                case Opcodes.IXOR -> i ^ j;
                case Opcodes.ISHL -> i << j;
                case Opcodes.ISHR -> i >> j;
                case Opcodes.IUSHR -> i >>> j;
                default -> null;
            };
        }
        if (a instanceof Long i && b instanceof Long j) {
            return switch (opcode) {
                case Opcodes.LADD -> i + j;
                case Opcodes.LSUB -> i - j;
                case Opcodes.LMUL -> i * j;
                case Opcodes.LAND -> i & j;
                case Opcodes.LOR -> i | j;
                case Opcodes.LXOR -> i ^ j;
                default -> null;
            };
        }
        if (a instanceof Long i && b instanceof Integer j) {
            return switch (opcode) {
                case Opcodes.LSHL -> i << j;
                case Opcodes.LSHR -> i >> j;
                case Opcodes.LUSHR -> i >>> j;
                default -> null;
            };
        }
        return null;
    }

    /** A conversion or negation of a folded constant; null for anything else. */
    private static Object converted(int opcode, Object a) {
        if (a instanceof Integer i) {
            return switch (opcode) {
                case Opcodes.INEG -> -i;
                case Opcodes.I2L -> (long) i;
                case Opcodes.I2B -> (int) (byte) (int) i;
                case Opcodes.I2C -> (int) (char) (int) i;
                case Opcodes.I2S -> (int) (short) (int) i;
                default -> null;
            };
        }
        if (a instanceof Long l) {
            return switch (opcode) {
                case Opcodes.LNEG -> -l;
                case Opcodes.L2I -> (int) (long) l;
                default -> null;
            };
        }
        return null;
    }

    private static Derived union(int size, Derived a, Derived b) {
        if (a.loads().isEmpty() && b.loads().isEmpty()) {
            return plain(size);
        }
        Set<AbstractInsnNode> all = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        all.addAll(a.loads());
        all.addAll(b.loads());
        return new Derived(size, all, MANY);
    }

    private final class Flow extends Interpreter<Derived> {
        Flow() {
            super(Opcodes.ASM9);
        }

        @Override
        public Derived newValue(Type type) {
            return type == null ? ONE : type == Type.VOID_TYPE ? null : plain(type.getSize());
        }

        @Override
        public Derived newOperation(AbstractInsnNode insn) {
            interpreted++;
            Derived d = newOperationWithConstants(insn);
            return constantsWanted || d.constant() == MANY ? d : plain(d.size());
        }

        private Derived newOperationWithConstants(AbstractInsnNode insn) {
            return switch (insn.getOpcode()) {
                case Opcodes.GETSTATIC -> new Derived(
                        Type.getType(((FieldInsnNode) insn).desc).getSize(), Set.of(insn), MANY);
                case Opcodes.ICONST_M1,
                        Opcodes.ICONST_0,
                        Opcodes.ICONST_1,
                        Opcodes.ICONST_2,
                        Opcodes.ICONST_3,
                        Opcodes.ICONST_4,
                        Opcodes.ICONST_5 -> constant(1, insn.getOpcode() - Opcodes.ICONST_0);
                case Opcodes.BIPUSH, Opcodes.SIPUSH -> constant(1, ((org.objectweb.asm.tree.IntInsnNode) insn).operand);
                case Opcodes.LCONST_0, Opcodes.LCONST_1 -> constant(2, (long) (insn.getOpcode() - Opcodes.LCONST_0));
                case Opcodes.DCONST_0, Opcodes.DCONST_1 -> TWO;
                case Opcodes.LDC -> {
                    Object c = ((LdcInsnNode) insn).cst;
                    yield c instanceof Integer || c instanceof Long
                            ? constant(c instanceof Long ? 2 : 1, c)
                            : plain(c instanceof Double ? 2 : 1);
                }
                default -> ONE;
            };
        }

        @Override
        public Derived copyOperation(AbstractInsnNode insn, Derived value) {
            interpreted++;
            return value;
        }

        @Override
        public Derived unaryOperation(AbstractInsnNode insn, Derived value) {
            interpreted++;
            switch (insn.getOpcode()) {
                case Opcodes.GETFIELD -> {
                    escape(value); // The receiver: a null one throws.
                    return new Derived(Type.getType(((FieldInsnNode) insn).desc).getSize(), Set.of(insn), MANY);
                }
                case Opcodes.PUTSTATIC -> {
                    store(insn, value);
                    return null;
                }
                case Opcodes.IINC,
                        Opcodes.INEG,
                        Opcodes.I2B,
                        Opcodes.I2C,
                        Opcodes.I2S,
                        Opcodes.L2I,
                        Opcodes.I2L,
                        Opcodes.LNEG -> {
                    int op = insn.getOpcode();
                    int size = op == Opcodes.I2L || op == Opcodes.LNEG ? 2 : 1;
                    int incr = op == Opcodes.IINC ? ((org.objectweb.asm.tree.IincInsnNode) insn).incr : 0;
                    Derived folded = fold(
                            size,
                            value,
                            null,
                            (a, b) -> op == Opcodes.IINC
                                    ? (a instanceof Integer i ? (Object) (i + incr) : null)
                                    : converted(op, a));
                    if (folded != null) {
                        return folded;
                    }
                    return value.loads().isEmpty() ? plain(size) : new Derived(size, value.loads(), MANY);
                }
                case Opcodes.FNEG,
                        Opcodes.F2I,
                        Opcodes.D2I,
                        Opcodes.I2F,
                        Opcodes.L2F,
                        Opcodes.D2F,
                        Opcodes.INSTANCEOF -> {
                    return value.loads().isEmpty() ? ONE : new Derived(1, value.loads(), MANY);
                }
                case Opcodes.DNEG, Opcodes.I2D, Opcodes.L2D, Opcodes.F2L, Opcodes.F2D, Opcodes.D2L -> {
                    return value.loads().isEmpty() ? TWO : new Derived(2, value.loads(), MANY);
                }
                default -> {
                    // A branch, a switch, a return, a throw, a monitor, a cast, an array's length or size: what follows
                    // depends on it.
                    escape(value);
                    return ONE;
                }
            }
        }

        @Override
        public Derived binaryOperation(AbstractInsnNode insn, Derived a, Derived b) {
            interpreted++;
            switch (insn.getOpcode()) {
                case Opcodes.PUTFIELD -> {
                    escape(a); // The receiver: where the store goes, and whether it throws.
                    store(insn, b);
                    return null;
                }
                case Opcodes.IADD,
                        Opcodes.ISUB,
                        Opcodes.IMUL,
                        Opcodes.ISHL,
                        Opcodes.ISHR,
                        Opcodes.IUSHR,
                        Opcodes.IAND,
                        Opcodes.IOR,
                        Opcodes.IXOR -> {
                    int op = insn.getOpcode();
                    Derived folded = fold(1, a, b, (x, y) -> arithmetic(op, x, y));
                    return folded != null ? folded : union(1, a, b);
                }
                case Opcodes.LADD,
                        Opcodes.LSUB,
                        Opcodes.LMUL,
                        Opcodes.LSHL,
                        Opcodes.LSHR,
                        Opcodes.LUSHR,
                        Opcodes.LAND,
                        Opcodes.LOR,
                        Opcodes.LXOR -> {
                    int op = insn.getOpcode();
                    Derived folded = fold(2, a, b, (x, y) -> arithmetic(op, x, y));
                    return folded != null ? folded : union(2, a, b);
                }
                case Opcodes.FADD,
                        Opcodes.FSUB,
                        Opcodes.FMUL,
                        Opcodes.FDIV,
                        Opcodes.FREM,
                        Opcodes.LCMP,
                        Opcodes.FCMPL,
                        Opcodes.FCMPG,
                        Opcodes.DCMPL,
                        Opcodes.DCMPG -> {
                    return union(1, a, b);
                }
                case Opcodes.DADD, Opcodes.DSUB, Opcodes.DMUL, Opcodes.DDIV, Opcodes.DREM -> {
                    return union(2, a, b);
                }
                case Opcodes.LALOAD, Opcodes.DALOAD -> {
                    return element(insn, 2, a, b);
                }
                case Opcodes.IALOAD,
                        Opcodes.FALOAD,
                        Opcodes.AALOAD,
                        Opcodes.BALOAD,
                        Opcodes.CALOAD,
                        Opcodes.SALOAD -> {
                    return element(insn, 1, a, b);
                }
                case Opcodes.IDIV, Opcodes.IREM, Opcodes.LDIV, Opcodes.LREM -> {
                    escape(a, b); // A divisor that may be zero.
                    int size = insn.getOpcode() == Opcodes.LDIV || insn.getOpcode() == Opcodes.LREM ? 2 : 1;
                    return union(size, a, b); // For an index: what has escaped is no source of a store.
                }
                default -> {
                    escape(a, b); // A comparison and branch.
                    return ONE;
                }
            }
        }

        @Override
        public Derived ternaryOperation(AbstractInsnNode insn, Derived a, Derived b, Derived c) {
            escape(a, b, c); // An element store: the model isn't told what its value came from.
            return null;
        }

        @Override
        public Derived naryOperation(AbstractInsnNode insn, List<? extends Derived> values) {
            for (Derived v : values) {
                escape(v);
            }
            int at = indexOf(insn);
            if (at >= 0) {
                indexed(insn, values.get(at));
            }
            if (isAccess(insn)) {
                return new Derived(Type.getReturnType(((MethodInsnNode) insn).desc).getSize(), Set.of(insn), MANY);
            }
            Type result = insn instanceof MethodInsnNode call
                    ? Type.getReturnType(call.desc)
                    : insn instanceof InvokeDynamicInsnNode indy ? Type.getReturnType(indy.desc) : null;
            if (result != null && result != Type.VOID_TYPE && computes(insn)) {
                Derived all = plain(result.getSize());
                for (Derived v : values) {
                    all = union(result.getSize(), all, v);
                }
                return all;
            }
            return result == null ? ONE : result == Type.VOID_TYPE ? null : plain(result.getSize());
        }

        @Override
        public void returnOperation(AbstractInsnNode insn, Derived value, Derived expected) {
            escape(value);
        }

        @Override
        public Derived merge(Derived a, Derived b) {
            if (a == b
                    || a.constant() == MANY && b.constant() == MANY && b.loads().isEmpty()) {
                return a; // Nothing joined in: no load, no constant (most slots, most joins).
            }
            Set<Object> x = constants(a);
            Set<Object> y = constants(b);
            Object constant = x != null && y != null ? joined(x, y) : null;
            if (constant == null) {
                constant = MANY;
            }
            boolean hasB = a.loads().containsAll(b.loads());
            if (hasB && java.util.Objects.equals(constant, a.constant())) {
                return a;
            }
            // A value's loads are never changed once it is made, so a side that has the other's is the join's.
            Set<AbstractInsnNode> all;
            if (hasB) {
                all = a.loads();
            } else if (b.loads().containsAll(a.loads())) {
                all = b.loads();
            } else {
                all = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
                all.addAll(a.loads());
                all.addAll(b.loads());
            }
            return new Derived(Math.min(a.size(), b.size()), all, constant);
        }
    }

    /** A constant as a field of type {@code desc} holds it, or null if it isn't a primitive the layer speculates. */
    static Object as(Object constant, String desc) {
        if (!(constant instanceof Number n)) {
            return null;
        }
        return switch (desc) {
            case "Z" -> (n.intValue() & 1) != 0;
            case "B" -> (byte) n.intValue();
            case "S" -> (short) n.intValue();
            case "C" -> (char) n.intValue();
            case "I" -> n.intValue();
            case "J" -> n.longValue();
            default -> null;
        };
    }
}

package nz.rd.determino.interp.vm;

import static org.objectweb.asm.Opcodes.*;

import nz.rd.determino.interp.cpu.Late;
import nz.rd.determino.interp.sched.Places;
import nz.rd.determino.interp.sched.Sleep.Footprint;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.cpu.Memory;
import nz.rd.determino.interp.jit.AccessCode.Mode;
import nz.rd.determino.interp.jit.Wide;
import nz.rd.determino.interp.jit.Wide.Words;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * The bytecode's own meaning (JVMS chapter 6), one instruction a step. An instruction that can't go on yet (a class to
 * initialize first, a monitor held, an access not yet scheduled) changes nothing and is done again later: so every
 * case checks before it pops.
 */
final class Interp {
    private final Machine vm;

    Interp(Machine vm) {
        this.vm = vm;
    }

    /** A failed cast in a JVM's words: both classes, and where each is. */
    private String castMessage(Klass from, Klass to) {
        String a = from.name.replace('/', '.');
        String b = to.name.replace('/', '.');
        String whereA = where(from);
        String whereB = where(to);
        return "class " + a + " cannot be cast to class " + b + " ("
                + (whereA.equals(whereB) ? a + " and " + b + " are in " + whereA : a + " is in " + whereA + "; " + b + " is in " + whereB) + ")";
    }

    /** An array is where its innermost elements' class is; one of a primitive type is in java.base. */
    private String where(Klass k) {
        while (k.isArray()) {
            k = k.component;
        }
        return k.primitive ? vm.source.whereIs("java/lang/Object") : LoaderNatives.whereIs(vm, k);
    }

    void step(GuestThread t) {
        if (t.pendingThrow != null) {
            unwind(t);
            return;
        }
        Frame f = t.top();
        Klass.Method m = f.m;
        if (f.pc == 0 && f.locked == null && m.isSynchronized()) {
            // A synchronized method whose frame the machine pushed itself (a thread's run, a call by reflection or a
            // method handle, main): it takes its monitor as its first step, as one called by an instruction does
            // before its frame is there.
            Ref lock = m.isStatic() ? vm.mirror(m.owner) : (Ref) f.locals[0];
            if (vm.visible(t, lock, -1, true) && vm.enter(t, lock)) {
                f.locked = lock;
            }
            return;
        }
        AbstractInsnNode in = m.code[f.pc];
        int op = in.getOpcode();
        if (op < 0) {
            f.pc++;
            return;
        }
        if (in.getNext() != null && op == LDC && marks(in.getNext()) && ((LdcInsnNode) in).cst instanceof String name) {
            t.passed.add(name);
            f.pc += 2; // the name isn't even made: with a mark or without it the run is the same
            return;
        }
        f.inCall = false;
        f.dep = 0;
        if (op == INVOKESTATIC && marks(in)) { // a name worked out by the program
            t.passed.add(vm.hostString(f.pop()));
            f.pc++;
            return;
        }
        if (vm.mem.valuesMayBeLate() && !settled(t, f, in, op)) {
            return;
        }
        if (vm.knows != null && vm.concurrent) {
            if ((op >= INVOKEVIRTUAL && op <= INVOKEDYNAMIC) || op == MONITORENTER || op == MONITOREXIT || op == ATHROW
                    || (op >= NEW && op <= ANEWARRAY) || op == MULTIANEWARRAY || (op >= IRETURN && op <= RETURN)) {
                vm.knows.forget(t.id);
            } else if (in instanceof JumpInsnNode || op == TABLESWITCH || op == LOOKUPSWITCH) {
                vm.knows.branch(t.id);
            }
        }
        switch (op) {
            case NOP -> { }
            case ACONST_NULL -> f.push(null);
            case ICONST_M1, ICONST_0, ICONST_1, ICONST_2, ICONST_3, ICONST_4, ICONST_5 -> f.push(op - ICONST_0);
            case LCONST_0, LCONST_1 -> f.push((long) (op - LCONST_0));
            case FCONST_0, FCONST_1, FCONST_2 -> f.push((float) (op - FCONST_0));
            case DCONST_0, DCONST_1 -> f.push((double) (op - DCONST_0));
            case BIPUSH, SIPUSH -> f.push(((IntInsnNode) in).operand);
            case LDC -> {
                Object c = ((LdcInsnNode) in).cst;
                if (c instanceof String s) {
                    if (!vm.mayIntern(t, s, true)) {
                        return;
                    }
                    f.push(vm.intern(s));
                } else if (c instanceof Type ty) {
                    if (ty.getSort() == Type.METHOD) {
                        throw vm.unmodelled("ldc of a method type, in " + m);
                    }
                    f.push(vm.mirror(vm.klass(ty.getInternalName())));
                } else if (c instanceof Number) {
                    f.push(c);
                } else {
                    throw vm.unmodelled("ldc of " + c.getClass().getSimpleName() + ", in " + m);
                }
            }
            case ILOAD, LLOAD, FLOAD, DLOAD, ALOAD -> {
                int v = ((VarInsnNode) in).var;
                f.push(f.locals[v], f.localDeps[v]);
            }
            case ISTORE, LSTORE, FSTORE, DSTORE, ASTORE -> {
                int v = ((VarInsnNode) in).var;
                f.locals[v] = f.popRaw();
                f.localDeps[v] = f.dep;
            }
            case IALOAD, LALOAD, FALOAD, DALOAD, AALOAD, BALOAD, CALOAD, SALOAD -> {
                Arr a = (Arr) f.peek(1);
                int i = (Integer) f.peek(0);
                if (!checkIndex(t, a, i)) {
                    return;
                }
                Words words = op == LALOAD || op == DALOAD ? words(f, Wide.Where.ELEMENT, op == LALOAD, Mode.PLAIN, false) : Words.WHOLE;
                if (!vm.visible(t, a, i, false, words == Words.WHOLE)) {
                    return; // a word read is a read in this very step, not one that finishes later
                }
                if (words != Words.WHOLE) {
                    Object v = readWords(t, f, new Loc(a, i), words, Mode.PLAIN, 2);
                    if (v == null) {
                        return;
                    }
                    f.push(v, f.dep);
                } else {
                    f.pop();
                    f.pop();
                    vm.mem.nextLoadMayStayLate();
                    Object v = vm.access.read(t.id, new Loc(a, i), f.dep, Mode.PLAIN);
                    f.push(v, vm.mem.join(f.dep, vm.mem.lastDep()));
                }
            }
            case IASTORE, LASTORE, FASTORE, DASTORE, AASTORE, BASTORE, CASTORE, SASTORE -> {
                Arr a = (Arr) f.peek(2);
                int i = (Integer) f.peek(1);
                if (!checkIndex(t, a, i)) {
                    return;
                }
                if (op == AASTORE && f.peek(0) != null && !((Ref) f.peek(0)).klass.isSubclassOf(a.klass.component)) {
                    vm.throwNew(t, "java/lang/ArrayStoreException", ((Ref) f.peek(0)).klass.name.replace('/', '.'));
                    return;
                }
                if (!vm.visible(t, a, i, true, true)) {
                    return;
                }
                Words words = op == LASTORE || op == DASTORE ? words(f, Wide.Where.ELEMENT, op == LASTORE, Mode.PLAIN, true) : Words.WHOLE;
                Object v = f.pop();
                long vd = f.dep;
                f.dep = 0;
                f.pop();
                f.pop();
                if (words != Words.WHOLE) {
                    writeWords(t, new Loc(a, i), v, words, f.dep, vd, Mode.PLAIN);
                } else {
                    vm.access.write(t.id, new Loc(a, i), v, f.dep, vd, Mode.PLAIN);
                }
            }
            case POP -> f.sp--;
            case POP2 -> f.sp -= wide(f.peekRaw(0)) ? 1 : 2;
            case DUP -> f.push(f.peekRaw(0), f.stackDeps[f.sp - 1]);
            case DUP_X1 -> insert(f, 1, 1);
            case DUP_X2 -> insert(f, 1, wide(f.peekRaw(1)) ? 1 : 2);
            case DUP2 -> {
                if (wide(f.peekRaw(0))) {
                    f.push(f.peekRaw(0), f.stackDeps[f.sp - 1]);
                } else {
                    f.push(f.peekRaw(1), f.stackDeps[f.sp - 2]);
                    f.push(f.peekRaw(1), f.stackDeps[f.sp - 2]);
                }
            }
            case DUP2_X1 -> insert(f, wide(f.peekRaw(0)) ? 1 : 2, 1);
            case DUP2_X2 -> {
                int n = wide(f.peekRaw(0)) ? 1 : 2;
                insert(f, n, wide(f.peekRaw(n)) ? 1 : 2);
            }
            case SWAP -> {
                Object a = f.stack[f.sp - 1];
                long ad = f.stackDeps[f.sp - 1];
                f.stack[f.sp - 1] = f.stack[f.sp - 2];
                f.stackDeps[f.sp - 1] = f.stackDeps[f.sp - 2];
                f.stack[f.sp - 2] = a;
                f.stackDeps[f.sp - 2] = ad;
            }
            case IADD, ISUB, IMUL, IAND, IOR, IXOR, ISHL, ISHR, IUSHR, LADD, LSUB, LMUL, LAND, LOR, LXOR, LSHL, LSHR, LUSHR,
                    FADD, FSUB, FMUL, FDIV, FREM, DADD, DSUB, DMUL, DDIV, DREM, INEG, LNEG, FNEG, DNEG,
                    I2L, I2F, I2D, L2I, L2F, L2D, F2I, F2L, F2D, D2I, D2L, D2F, I2B, I2C, I2S, LCMP, FCMPL, FCMPG, DCMPL, DCMPG -> {
                int n = (op >= INEG && op <= DNEG) || (op >= I2L && op <= I2S) ? 1 : 2;
                boolean late = false;
                for (int i = 1; i <= n; i++) {
                    late |= f.stack[f.sp - i] instanceof Late;
                }
                if (!late) {
                    pure(f, op);
                } else {
                    // Only computing: the result waits on the same loads, as a register does.
                    Object[] from = new Object[n];
                    for (int i = n - 1; i >= 0; i--) {
                        from[i] = f.popRaw();
                    }
                    // Opcodes run int, long, float, double from IADD to DNEG, and int, long from ISHL to LXOR.
                    boolean wide = (op >= IADD && op <= DNEG && (op - IADD) % 2 == 1) || (op >= ISHL && op <= LXOR && (op - ISHL) % 2 == 1)
                            || op == I2L || op == I2D || op == L2D || op == F2L || op == F2D || op == D2L;
                    Memory mem = vm.mem;
                    f.push(Late.of(values -> {
                        Frame scratch = new Frame(mem);
                        for (Object v : values) {
                            scratch.push(v);
                        }
                        pure(scratch, op);
                        return scratch.pop();
                    }, op, wide, from), f.dep);
                }
            }
            case IDIV, IREM -> {
                if ((Integer) f.peek(0) == 0) {
                    vm.throwNew(t, "java/lang/ArithmeticException", "/ by zero");
                    return;
                }
                int b = f.popInt();
                int a = f.popInt();
                f.push(op == IDIV ? a / b : a % b);
            }
            case LDIV, LREM -> {
                if ((Long) f.peek(0) == 0) {
                    vm.throwNew(t, "java/lang/ArithmeticException", "/ by zero");
                    return;
                }
                long b = f.popLong();
                long a = f.popLong();
                f.push(op == LDIV ? a / b : a % b);
            }
            case IINC -> {
                IincInsnNode i = (IincInsnNode) in;
                f.locals[i.var] = f.locals[i.var] instanceof Late l ? Late.of(v -> (Integer) v[0] + (Integer) v[1], IINC, false, l, i.incr) : (Object) ((Integer) f.locals[i.var] + i.incr);
            }
            case IFEQ, IFNE, IFLT, IFGE, IFGT, IFLE -> {
                int a = f.popInt();
                branch(t, f, in, switch (op) {
                    case IFEQ -> a == 0;
                    case IFNE -> a != 0;
                    case IFLT -> a < 0;
                    case IFGE -> a >= 0;
                    case IFGT -> a > 0;
                    default -> a <= 0;
                });
                return;
            }
            case IF_ICMPEQ, IF_ICMPNE, IF_ICMPLT, IF_ICMPGE, IF_ICMPGT, IF_ICMPLE -> {
                int b = f.popInt();
                int a = f.popInt();
                branch(t, f, in, switch (op) {
                    case IF_ICMPEQ -> a == b;
                    case IF_ICMPNE -> a != b;
                    case IF_ICMPLT -> a < b;
                    case IF_ICMPGE -> a >= b;
                    case IF_ICMPGT -> a > b;
                    default -> a <= b;
                });
                return;
            }
            case IF_ACMPEQ, IF_ACMPNE -> {
                Object b = f.pop();
                Object a = f.pop();
                branch(t, f, in, (a == b) == (op == IF_ACMPEQ));
                return;
            }
            case IFNULL, IFNONNULL -> {
                branch(t, f, in, (f.pop() == null) == (op == IFNULL));
                return;
            }
            case GOTO -> {
                f.pc = target(f, ((JumpInsnNode) in).label);
                return;
            }
            case TABLESWITCH -> {
                TableSwitchInsnNode s = (TableSwitchInsnNode) in;
                int v = f.popInt();
                vm.mem.branch(t.id, f.dep);
                f.pc = target(f, v < s.min || v > s.max ? s.dflt : s.labels.get(v - s.min));
                return;
            }
            case LOOKUPSWITCH -> {
                LookupSwitchInsnNode s = (LookupSwitchInsnNode) in;
                int i = s.keys.indexOf(f.popInt());
                vm.mem.branch(t.id, f.dep);
                f.pc = target(f, i < 0 ? s.dflt : s.labels.get(i));
                return;
            }
            case IRETURN, LRETURN, FRETURN, DRETURN, ARETURN, RETURN -> {
                Object v = op == RETURN ? null : f.pop();
                if (f.locked != null && !vm.visible(t, f.locked, -1, true)) {
                    if (op != RETURN) {
                        f.push(v, f.dep);
                    }
                    return;
                }
                if (f.initializing != null && !vm.mayEndInit(t, f.initializing)) {
                    if (op != RETURN) {
                        f.push(v, f.dep);
                    }
                    return;
                }
                returnFrom(t, f, v, op != RETURN);
                return;
            }
            case GETSTATIC, PUTSTATIC, GETFIELD, PUTFIELD -> {
                if (!field(t, f, op, (FieldInsnNode) in)) {
                    return;
                }
            }
            case INVOKEVIRTUAL, INVOKESPECIAL, INVOKESTATIC, INVOKEINTERFACE -> {
                invoke(t, f, op, (MethodInsnNode) in);
                return;
            }
            case INVOKEDYNAMIC -> {
                Klass.Method target = (Klass.Method) m.resolved[f.pc];
                if (target == null) {
                    target = vm.indy.link(m.owner, (InvokeDynamicInsnNode) in, m.key() + "@" + f.pc);
                    m.resolved[f.pc] = target;
                }
                call(t, f, target, null);
                return;
            }
            case NEW -> {
                Klass k = resolveKlass(f, ((TypeInsnNode) in).desc);
                if (!vm.ensureInit(t, k)) {
                    return;
                }
                f.push(vm.newObject(t, k));
            }
            case NEWARRAY -> {
                if (negative(t, (Integer) f.peek(0))) {
                    return;
                }
                String d = switch (((IntInsnNode) in).operand) {
                    case T_BOOLEAN -> "[Z";
                    case T_CHAR -> "[C";
                    case T_FLOAT -> "[F";
                    case T_DOUBLE -> "[D";
                    case T_BYTE -> "[B";
                    case T_SHORT -> "[S";
                    case T_INT -> "[I";
                    default -> "[J";
                };
                f.push(vm.newArray(t, vm.klass(d), f.popInt()));
            }
            case ANEWARRAY -> {
                if (negative(t, (Integer) f.peek(0))) {
                    return;
                }
                Klass k = resolveKlass(f, ((TypeInsnNode) in).desc);
                f.push(vm.newArray(t, vm.arrayOf(k), f.popInt()));
            }
            case MULTIANEWARRAY -> {
                MultiANewArrayInsnNode n = (MultiANewArrayInsnNode) in;
                int[] dims = new int[n.dims];
                for (int i = 0; i < n.dims; i++) {
                    if (negative(t, (Integer) f.peek(i))) {
                        return;
                    }
                }
                for (int i = n.dims - 1; i >= 0; i--) {
                    dims[i] = f.popInt();
                }
                f.push(multi(t, vm.klass(n.desc), dims, 0));
            }
            case ARRAYLENGTH -> {
                if (f.peek(0) == null) {
                    vm.throwNew(t, "java/lang/NullPointerException", null);
                    return;
                }
                f.push(((Arr) f.pop()).length);
            }
            case ATHROW -> {
                if (f.peek(0) == null) {
                    vm.throwNew(t, "java/lang/NullPointerException", null);
                    return;
                }
                t.pendingThrow = (Ref) f.pop();
                return;
            }
            case CHECKCAST -> {
                Ref r = (Ref) f.peek(0);
                Klass k = resolveKlass(f, ((TypeInsnNode) in).desc);
                if (r != null && !r.klass.isSubclassOf(k)) {
                    vm.throwNew(t, "java/lang/ClassCastException", castMessage(r.klass, k));
                    return;
                }
            }
            case INSTANCEOF -> {
                Klass k = resolveKlass(f, ((TypeInsnNode) in).desc);
                Ref r = (Ref) f.pop();
                f.push(r != null && r.klass.isSubclassOf(k) ? 1 : 0);
            }
            case MONITORENTER -> {
                Ref r = (Ref) f.peek(0);
                if (r == null) {
                    vm.throwNew(t, "java/lang/NullPointerException", null);
                    return;
                }
                if (!vm.visible(t, r, -1, true) || !vm.enter(t, r)) {
                    return;
                }
                f.pop();
            }
            case MONITOREXIT -> {
                Ref r = (Ref) f.peek(0);
                if (r == null) {
                    vm.throwNew(t, "java/lang/NullPointerException", null);
                    return;
                }
                if (!vm.visible(t, r, -1, true)) {
                    return;
                }
                if (!vm.exit(t, r)) {
                    vm.throwNew(t, "java/lang/IllegalMonitorStateException", null);
                    return;
                }
                f.pop();
            }
            default -> throw vm.unmodelled("bytecode " + op + " in " + m);
        }
        f.pc++;
    }

    private static boolean wide(Object v) {
        return v instanceof Late l ? l.wide : v instanceof Long || v instanceof Double;
    }

    /** Copies the top {@code n} values to below the {@code under} values beneath them: the dup_x family. */
    private static void insert(Frame f, int n, int under) {
        int total = n + under;
        Object[] vals = new Object[total];
        long[] deps = new long[total];
        for (int i = 0; i < total; i++) {
            vals[i] = f.stack[f.sp - total + i];
            deps[i] = f.stackDeps[f.sp - total + i];
        }
        f.sp -= total;
        for (int i = under; i < total; i++) {
            f.push(vals[i], deps[i]);
        }
        for (int i = 0; i < total; i++) {
            f.push(vals[i], deps[i]);
        }
    }

    /**
     * Before an instruction that uses values: each unfinished load's value on the stack that the program has not yet
     * gone on with is settled, one a step, each a step of its own that reads the load's place (so that a search knows
     * of the read). A conditional branch on such a value may instead be predicted either way. Instructions that only
     * push or move leave such values as they are. False: the thread waits to be scheduled, or the branch is done.
     *
     * <p>Simpler than a processor, and only hiding behaviour: an instruction that uses anything settles everything on
     * its frame's stack, so a value is not carried unsettled through a call.
     */
    private boolean settled(GuestThread t, Frame f, AbstractInsnNode in, int op) {
        if (op <= LDC || (op >= ILOAD && op <= ALOAD) || (op >= ISTORE && op <= ASTORE) || (op >= POP && op <= SWAP)
                || op == GETSTATIC || op == NEW || op == GOTO || op == RETURN || op == IINC
                || (op >= IADD && op <= DCMPG && op != IDIV && op != IREM && op != LDIV && op != LREM)) {
            return true; // these only move or compute
        }
        int top = f.sp;
        if ((op == PUTFIELD || op == PUTSTATIC) && "ZBCS".indexOf(((FieldInsnNode) in).desc.charAt(0)) < 0
                && !(vm.access.splitsWide() && "JD".indexOf(((FieldInsnNode) in).desc.charAt(0)) >= 0)) {
            top--; // the value stored is only moved
        }
        boolean branch = (op >= IFEQ && op <= IF_ACMPNE) || op == IFNULL || op == IFNONNULL;
        int operands = !branch ? 0 : op >= IF_ICMPEQ && op <= IF_ACMPNE ? 2 : 1;
        Late unknown = null;
        for (int i = f.sp - operands; i < f.sp && unknown == null; i++) {
            unknown = f.stack[i] instanceof Late l ? l.pending() : null;
        }
        if (unknown != null && t.predicted < vm.predictions) {
            if (!vm.visible(t, reads(unknown))) {
                return false;
            }
            // 0: go on with what the load would read now. 1, 2: predict the branch taken, not taken.
            int how = vm.chooser.choose("predict", 3);
            if (how == 0) {
                unknown.get();
            } else {
                t.predicted++;
                boolean taken = how == 1;
                Object b = operands == 2 ? f.popRaw() : null;
                Object a = f.popRaw();
                Late.of(v -> test(op, v[0], v[1]), op, false, a, b).expect(v -> (Boolean) v == taken, op, taken, a, b);
                branch(t, f, in, taken);
                return false;
            }
        }
        for (int i = 0; i < top; i++) {
            while (f.stack[i] instanceof Late l && l.unresolved()) {
                Late p = l.pending();
                if (!vm.visible(t, reads(p))) {
                    return false; // each a step of its own
                }
                p.get();
            }
        }
        return true;
    }

    private Footprint reads(Late load) {
        return Footprint.of(Places.holderId(load.place().base), load.place().index, vm.mem.readsOrderWrites());
    }

    /** Whether a conditional branch is taken on {@code a} (and {@code b}, for the two-operand forms). */
    private static boolean test(int op, Object a, Object b) {
        return switch (op) {
            case IFEQ -> (Integer) a == 0;
            case IFNE -> (Integer) a != 0;
            case IFLT -> (Integer) a < 0;
            case IFGE -> (Integer) a >= 0;
            case IFGT -> (Integer) a > 0;
            case IFLE -> (Integer) a <= 0;
            case IF_ICMPEQ -> ((Integer) a).intValue() == (Integer) b;
            case IF_ICMPNE -> ((Integer) a).intValue() != (Integer) b;
            case IF_ICMPLT -> (Integer) a < (Integer) b;
            case IF_ICMPGE -> (Integer) a >= (Integer) b;
            case IF_ICMPGT -> (Integer) a > (Integer) b;
            case IF_ICMPLE -> (Integer) a <= (Integer) b;
            case IF_ACMPEQ -> a == b;
            case IF_ACMPNE -> a != b;
            case IFNULL -> a == null;
            case IFNONNULL -> a != null;
            default -> throw new IllegalArgumentException("not a conditional branch: " + op);
        };
    }

    /** The instructions that only compute, on values that are known: they touch nothing but the frame's stack. */
    private static void pure(Frame f, int op) {
        switch (op) {
            case IADD, ISUB, IMUL, IAND, IOR, IXOR, ISHL, ISHR, IUSHR -> {
                int b = f.popInt();
                int a = f.popInt();
                f.push(switch (op) {
                    case IADD -> a + b;
                    case ISUB -> a - b;
                    case IMUL -> a * b;
                    case IAND -> a & b;
                    case IOR -> a | b;
                    case IXOR -> a ^ b;
                    case ISHL -> a << b;
                    case ISHR -> a >> b;
                    default -> a >>> b;
                });
            }
            case LADD, LSUB, LMUL, LAND, LOR, LXOR -> {
                long b = f.popLong();
                long a = f.popLong();
                f.push(switch (op) {
                    case LADD -> a + b;
                    case LSUB -> a - b;
                    case LMUL -> a * b;
                    case LAND -> a & b;
                    case LOR -> a | b;
                    default -> a ^ b;
                });
            }
            case LSHL, LSHR, LUSHR -> {
                int b = f.popInt();
                long a = f.popLong();
                f.push(op == LSHL ? a << b : op == LSHR ? a >> b : a >>> b);
            }
            case FADD, FSUB, FMUL, FDIV, FREM -> {
                float b = f.popFloat();
                float a = f.popFloat();
                f.push(switch (op) {
                    case FADD -> a + b;
                    case FSUB -> a - b;
                    case FMUL -> a * b;
                    case FDIV -> a / b;
                    default -> a % b;
                });
            }
            case DADD, DSUB, DMUL, DDIV, DREM -> {
                double b = f.popDouble();
                double a = f.popDouble();
                f.push(switch (op) {
                    case DADD -> a + b;
                    case DSUB -> a - b;
                    case DMUL -> a * b;
                    case DDIV -> a / b;
                    default -> a % b;
                });
            }
            case INEG -> f.push(-f.popInt());
            case LNEG -> f.push(-f.popLong());
            case FNEG -> f.push(-f.popFloat());
            case DNEG -> f.push(-f.popDouble());
            case I2L -> f.push((long) f.popInt());
            case I2F -> f.push((float) f.popInt());
            case I2D -> f.push((double) f.popInt());
            case L2I -> f.push((int) f.popLong());
            case L2F -> f.push((float) f.popLong());
            case L2D -> f.push((double) f.popLong());
            case F2I -> f.push((int) f.popFloat());
            case F2L -> f.push((long) f.popFloat());
            case F2D -> f.push((double) f.popFloat());
            case D2I -> f.push((int) f.popDouble());
            case D2L -> f.push((long) f.popDouble());
            case D2F -> f.push((float) f.popDouble());
            case I2B -> f.push((int) (byte) f.popInt());
            case I2C -> f.push((int) (char) f.popInt());
            case I2S -> f.push((int) (short) f.popInt());
            case LCMP -> {
                long b = f.popLong();
                long a = f.popLong();
                f.push(Long.compare(a, b));
            }
            case FCMPL, FCMPG -> {
                float b = f.popFloat();
                float a = f.popFloat();
                f.push(Float.isNaN(a) || Float.isNaN(b) ? (op == FCMPG ? 1 : -1) : a < b ? -1 : a == b ? 0 : 1);
            }
            case DCMPL, DCMPG -> {
                double b = f.popDouble();
                double a = f.popDouble();
                f.push(Double.isNaN(a) || Double.isNaN(b) ? (op == DCMPG ? 1 : -1) : a < b ? -1 : a == b ? 0 : 1);
            }
            default -> throw new IllegalArgumentException("not an instruction that only computes: " + op);
        }
    }

    private int target(Frame f, org.objectweb.asm.tree.LabelNode label) {
        return f.m.node.instructions.indexOf(label);
    }

    private void branch(GuestThread t, Frame f, AbstractInsnNode in, boolean taken) {
        vm.mem.branch(t.id, f.dep);
        f.pc = taken ? target(f, ((JumpInsnNode) in).label) : f.pc + 1;
    }

    private boolean checkIndex(GuestThread t, Arr a, int i) {
        if (a == null) {
            vm.throwNew(t, "java/lang/NullPointerException", null);
            return false;
        }
        if (i < 0 || i >= a.length) {
            vm.throwNew(t, "java/lang/ArrayIndexOutOfBoundsException", "Index " + i + " out of bounds for length " + a.length);
            return false;
        }
        return true;
    }

    private boolean negative(GuestThread t, int length) {
        if (length < 0) {
            vm.throwNew(t, "java/lang/NegativeArraySizeException", "" + length);
            return true;
        }
        return false;
    }

    private Ref multi(GuestThread t, Klass k, int[] dims, int d) {
        Arr a = vm.newArray(t, k, dims[d]);
        if (d + 1 < dims.length) {
            for (int i = 0; i < dims[d]; i++) {
                ((Object[]) a.data)[i] = multi(t, k.component, dims, d + 1);
            }
        }
        return a;
    }

    private Klass resolveKlass(Frame f, String name) {
        Object r = f.m.resolved[f.pc];
        if (r == null) {
            r = vm.klass(name);
            f.m.resolved[f.pc] = r;
        }
        return (Klass) r;
    }

    private boolean field(GuestThread t, Frame f, int op, FieldInsnNode in) {
        Klass.Field fd = (Klass.Field) f.m.resolved[f.pc];
        if (fd == null) {
            fd = vm.klass(in.owner).field(in.name);
            if (fd == null) {
                throw new Machine.GuestError("java/lang/NoSuchFieldError", in.owner + "." + in.name);
            }
            f.m.resolved[f.pc] = fd;
        }
        boolean isStatic = op == GETSTATIC || op == PUTSTATIC;
        boolean put = op == PUTSTATIC || op == PUTFIELD;
        if (isStatic && !vm.ensureInit(t, fd.owner)) {
            return false;
        }
        Loc.Holder holder = isStatic ? fd.owner : (Obj) f.peek(put ? 1 : 0);
        if (holder == null) {
            vm.throwNew(t, "java/lang/NullPointerException", null);
            return false;
        }
        Mode mode = fd.isVolatile() ? Mode.VOLATILE : Mode.PLAIN;
        boolean wide = fd.desc.equals("J") || fd.desc.equals("D");
        Words words = wide ? words(f, Wide.Where.FIELD, fd.desc.equals("J"), mode, put) : Words.WHOLE;
        boolean knowing = vm.knows != null && vm.concurrent;
        // A read that is two words is always made: what a compiler knows is used only for whole reads.
        boolean known = knowing && words == Words.WHOLE;
        // A store may be dropped only at a place threads race on: its overwriting store then races too. Whether a
        // known value is used is asked wherever another thread has written the field (Knows.use), raced on or not.
        boolean loud = known && vm.places.loud(holder, fd.slot);
        if (knowing && fd.isVolatile()) {
            vm.knows.volatileAccess(t.id);
        } else if (known && !put) {
            vm.knows.reads(t.id, new Loc(holder, fd.slot));
            Object v = vm.knows.use(t.id, new Loc(holder, fd.slot), f.m.key() + "@" + f.pc);
            if (v != nz.rd.determino.interp.jit.Knows.NOTHING) {
                if (!isStatic) {
                    f.pop();
                }
                f.push(v, 0); // no access is made: nothing for any other thread to be before or after
                return true;
            }
        }
        if (!vm.visible(t, holder, fd.slot, put, put || words == Words.WHOLE)) {
            return false; // a word read is a read in this very step, not one that finishes later
        }
        Loc loc = new Loc(holder, fd.slot);
        if (words != Words.WHOLE) {
            if (put) {
                Object v = f.pop();
                long vd = f.dep;
                f.dep = 0;
                if (!isStatic) {
                    f.pop();
                }
                writeWords(t, loc, v, words, f.dep, vd, mode);
                if (knowing && mode == Mode.PLAIN) {
                    vm.knows.wrote(t.id, loc, v); // however many stores it was, the compiler knows what it stored
                }
                return true;
            }
            Object v = readWords(t, f, loc, words, mode, isStatic ? 0 : 1);
            if (v == null) {
                return false;
            }
            f.push(v, f.dep);
            return true;
        }
        if (put) {
            // A value that is only moved into the field need not be known yet.
            Object v = "ZBCS".indexOf(fd.desc.charAt(0)) >= 0 ? f.pop() : f.popRaw();
            long vd = f.dep;
            f.dep = 0;
            if (!isStatic) {
                f.pop();
            }
            if (!(loud && mode == Mode.PLAIN && vm.knows.drops(t.id, loc, f.m.key() + "@" + f.pc, storesTwice(f.m, in)))) {
                vm.access.write(t.id, loc, narrow(fd.desc, v), f.dep, vd, mode);
            }
            if (known && mode == Mode.PLAIN) {
                vm.knows.wrote(t.id, loc, narrow(fd.desc, v));
            }
        } else {
            if (!isStatic) {
                f.pop();
            }
            vm.mem.nextLoadMayStayLate();
            Object v = vm.access.read(t.id, loc, f.dep, mode);
            f.push(v, vm.mem.join(f.dep, vm.mem.lastDep()));
            if (known && mode == Mode.PLAIN) {
                vm.knows.read(t.id, loc, v);
            }
        }
        return true;
    }

    /** Whether the method has another store to the field that {@code in} stores to. */
    private static boolean storesTwice(Klass.Method m, FieldInsnNode in) {
        for (AbstractInsnNode other : m.code) {
            if (other != in && (other.getOpcode() == PUTFIELD || other.getOpcode() == PUTSTATIC)
                    && ((FieldInsnNode) other).name.equals(in.name) && ((FieldInsnNode) other).owner.equals(in.owner)) {
                return true;
            }
        }
        return false;
    }

    /**
     * How the platform's code makes the access of a long or double that the instruction at pc is (jit.TwoWords). A
     * store's value is a constant to the compiler if the instruction just before pushed it.
     */
    private Words words(Frame f, Wide.Where where, boolean isLong, Mode mode, boolean store) {
        int before = store && f.pc > 0 ? f.m.code[f.pc - 1].getOpcode() : -1;
        boolean constant = before == LCONST_0 || before == LCONST_1 || before == DCONST_0 || before == DCONST_1
                || (before == LDC && ((LdcInsnNode) f.m.code[f.pc - 1]).cst instanceof Number);
        return vm.access.words(new Wide(where, isLong ? Wide.Type.LONG : Wide.Type.DOUBLE, mode, constant));
    }

    /**
     * Which word of a two-word access goes first. Where the code's order is not defined it is a choice of the run,
     * but only at an access that another thread can see (a scheduled step): at any other, no run differs by it.
     */
    private boolean highFirst(GuestThread t, Words words) {
        return words == Words.EITHER_ORDER && !vm.seenByOthers(t) ? false : vm.access.highFirst(words);
    }

    /** A long or double written as its two words, in the code's order: two stores, each the processor's to finish. */
    private void writeWords(GuestThread t, Loc loc, Object v, Words words, long va, long vd, Mode mode) {
        long bits = v instanceof Double d ? Double.doubleToRawLongBits(d) : (Long) v;
        boolean highFirst = highFirst(t, words);
        for (int i = 0; i < 2; i++) {
            if ((i == 0) == highFirst) {
                vm.access.write(t.id, loc.high(), (int) (bits >>> 32), va, vd, mode);
            } else {
                vm.access.write(t.id, loc.low(), (int) bits, va, vd, mode);
            }
        }
    }

    /**
     * A long or double read as its two words, in the code's order, each read a step of its own: the first time the
     * first word is read and nothing is returned, and the instruction is done again; then the second is read, the
     * instruction's {@code operands} are popped and the whole value returned.
     */
    private Object readWords(GuestThread t, Frame f, Loc loc, Words words, Mode mode, int operands) {
        if (f.firstWord == null) {
            f.highFirst = highFirst(t, words);
            f.firstWord = (Integer) vm.access.read(t.id, f.highFirst ? loc.high() : loc.low(), 0, mode);
            return null;
        }
        int first = f.firstWord;
        f.firstWord = null;
        for (int i = 0; i < operands; i++) {
            f.pop();
        }
        int second = (Integer) vm.access.read(t.id, f.highFirst ? loc.low() : loc.high(), f.dep, mode);
        return f.highFirst ? Loc.whole(second, first, loc.peek()) : Loc.whole(first, second, loc.peek());
    }

    static Object narrow(String desc, Object v) {
        return switch (desc.charAt(0)) {
            case 'Z' -> (Integer) v & 1;
            case 'B' -> (int) (byte) (int) (Integer) v;
            case 'C' -> (int) (char) (int) (Integer) v;
            case 'S' -> (int) (short) (int) (Integer) v;
            default -> v;
        };
    }

    /** Whether this is a call of {@code Determino.mark(name)}: a name for a place in the code, and nothing else to the run. */
    private static boolean marks(AbstractInsnNode in) {
        return in instanceof MethodInsnNode c && c.name.equals("mark") && c.owner.equals("nz/rd/determino/Determino");
    }

    private void invoke(GuestThread t, Frame f, int op, MethodInsnNode in) {
        Klass.Method resolved = (Klass.Method) f.m.resolved[f.pc];
        if (resolved == null) {
            Klass owner = vm.klass(in.owner);
            resolved = owner.method(in.name, in.desc);
            if (resolved == null && (in.owner.equals("java/lang/invoke/VarHandle") || in.owner.equals("java/lang/invoke/MethodHandle"))) {
                resolved = vm.natives.polymorphic(owner, in.name, in.desc);
            }
            if (resolved == null) {
                throw new Machine.GuestError("java/lang/NoSuchMethodError", in.owner + "." + in.name + in.desc);
            }
            f.m.resolved[f.pc] = resolved;
        }
        Klass.Method target = resolved;
        Ref receiver = null;
        if (op == INVOKESTATIC) {
            if (!vm.ensureInit(t, resolved.owner)) {
                return;
            }
        } else {
            receiver = (Ref) f.peek(resolved.argCount - 1);
            if (receiver == null) {
                vm.throwNew(t, "java/lang/NullPointerException", null);
                return;
            }
            if (op != INVOKESPECIAL && !resolved.polymorphic && (resolved.node.access & ACC_PRIVATE) == 0) {
                target = receiver.klass.select(in.name, in.desc);
                if (target == null || target.isAbstract() && vm.natives.model(target) == null) { // a model may stand for an abstract method (VarHandle has some)
                    if (receiver.klass.name.startsWith("java/lang/invoke/")) { // the JDK's workings of a handle, which the machine's own handles don't have
                        throw vm.unmodelled(receiver.klass.name + "." + in.name + in.desc);
                    }
                    vm.throwNew(t, "java/lang/AbstractMethodError", receiver.klass.name + "." + in.name + in.desc);
                    return;
                }
            }
        }
        call(t, f, target, receiver);
    }

    /** Calls {@code target} with the arguments on {@code f}'s stack, by its code or by its model. */
    void call(GuestThread t, Frame f, Klass.Method target, Ref receiver) {
        Natives.Model model = vm.natives.model(target);
        int n = target.argCount;
        if (model != null) {
            // A model reads the heap as it is: what this thread has not finished must be in it first. (Unsafe's and
            // VarHandle's accesses are accesses like the program's and go the way those go.)
            String owner = target.owner.name;
            // park and unpark are the runtime's (a mutex and a condition in HotSpot): everything before them has finished.
            boolean access = (owner.equals("jdk/internal/misc/Unsafe") && !target.name.equals("park") && !target.name.equals("unpark")) || owner.startsWith("java/lang/invoke/VarHandle");
            if (vm.mem.hasPending(t.id) && !access) {
                if (!vm.visible(t)) {
                    return;
                }
                vm.mem.settle(t.id);
            }
            Object[] args = new Object[n];
            long dep = 0;
            for (int i = 0; i < n; i++) {
                args[i] = Late.value(f.stack[f.sp - n + i]);
                dep = vm.mem.join(dep, f.stackDeps[f.sp - n + i]);
            }
            int sp = f.sp;
            f.sp -= n;
            f.pc++;
            f.inCall = true;
            t.callDep = dep;
            Object r = model.call(t, args);
            if (r == Natives.RETRY) {
                f.sp = sp;
                f.pc--;
                f.inCall = false;
                return;
            }
            for (int i = f.sp; i < sp; i++) {
                f.stack[i] = null;
            }
            if (r != Natives.CALLED && t.pendingThrow == null && t.top() == f && target.ret.getSort() != Type.VOID) {
                f.push(r, t.callDep);
            } else if (r != Natives.CALLED && target.ret.getSort() != Type.VOID && t.top() != f) {
                // The model threw (an exception's constructor is running above): nothing is returned.
            }
            return;
        }
        if (target.isNative()) {
            throw vm.unmodelled(Missing.words(target.owner.name, target.name, target.key().substring(target.key().indexOf('('))) + (Boolean.getBoolean("interp.stacks") ? "\n" + vm.stack(t, 60) : ""));
        }
        if (target.isAbstract()) {
            throw new Machine.GuestError("java/lang/AbstractMethodError", target.key());
        }
        if (!vm.roomFor(t, target)) {
            return; // StackOverflowError, thrown at this instruction
        }
        Ref lock = null;
        if (target.isSynchronized()) {
            lock = target.isStatic() ? vm.mirror(target.owner) : receiver;
            if (!vm.visible(t, lock, -1, true) || !vm.enter(t, lock)) {
                return;
            }
        }
        Frame callee = new Frame(target, vm.mem);
        callee.locked = lock;
        int local = 0;
        int base = f.sp - n;
        int a = 0;
        if (!target.isStatic()) {
            callee.locals[local] = f.stack[base];
            callee.localDeps[local++] = f.stackDeps[base];
            a = 1;
        }
        for (Type ty : target.args) {
            callee.locals[local] = f.stack[base + a];
            callee.localDeps[local] = f.stackDeps[base + a];
            local += ty.getSize();
            a++;
        }
        for (int i = base; i < f.sp; i++) {
            f.stack[i] = null;
        }
        f.sp = base;
        f.pc++;
        f.inCall = true;
        vm.push(t, callee);
    }

    private void returnFrom(GuestThread t, Frame f, Object v, boolean hasValue) {
        long dep = f.dep;
        if (f.locked != null) {
            vm.exit(t, f.locked);
        }
        if (f.m.name.equals("<init>") && f.m.owner.hasFinalInstanceFields) {
            vm.access.finalFieldsSet(t.id);
        }
        if (f.initializing != null) {
            vm.initDone(t, f.initializing);
        }
        vm.pop(t);
        if (f.onReturn != null) {
            f.onReturn.accept(v);
        } else if (hasValue && !t.frames.isEmpty()) {
            t.top().push(v, dep);
        }
    }

    private void unwind(GuestThread t) {
        Ref e = t.pendingThrow;
        t.pendingThrow = null;
        while (!t.frames.isEmpty()) {
            Frame f = t.top();
            int pc = f.inCall ? f.pc - 1 : f.pc;
            Klass.Method m = f.m;
            for (int i = 0; i < m.tryStart.length; i++) {
                if (pc >= m.tryStart[i] && pc < m.tryEnd[i] && (m.tryType[i] == null || e.klass.isSubclassOf(vm.klass(m.tryType[i])))) {
                    java.util.Arrays.fill(f.stack, null);
                    f.sp = 0;
                    f.push(e, 0);
                    f.pc = m.tryHandler[i];
                    f.inCall = false;
                    return;
                }
            }
            if (f.initializing != null && !vm.mayEndInit(t, f.initializing)) {
                t.pendingThrow = e; // thrown on from here when the thread is next chosen
                return;
            }
            if (f.locked != null) {
                // Leaving a synchronized method by an exception lets its monitor go: a step of its own where others
                // want the monitor, as at a return. (Without the question it was let go inside whatever step the
                // throw fell into, which had offered something else: found by the ledger once it watched monitors.)
                if (!vm.visible(t, f.locked, nz.rd.determino.interp.sched.Places.MONITOR, true)) {
                    t.pendingThrow = e;
                    return;
                }
                vm.exit(t, f.locked);
            }
            vm.pop(t);
            if (f.initializing != null) {
                vm.initFailed(t, f.initializing, (Obj) e);
                if (!e.klass.isSubclassOf(vm.klass("java/lang/Error"))) {
                    // JLS 12.4.2: what an initializer throws, if not an Error, reaches the class's user inside an ExceptionInInitializerError.
                    Klass wrapper = vm.klass("java/lang/ExceptionInInitializerError");
                    Obj error = vm.newObject(t, wrapper);
                    vm.invoke.push(t, wrapper.methods.get("<init>(Ljava/lang/Throwable;)V"), new Object[] {error, e}, v -> t.pendingThrow = error);
                    vm.initNow(t, wrapper);
                    return;
                }
            }
        }
        // A thread that dies of an exception gives it to its handler, if the program set one (JLS 11.3); with none set
        // the run ends there, the exception its outcome, where the JDK would print it and carry on.
        Klass thread = vm.klass("java/lang/Thread");
        if (!t.dispatched && t.object != null
                && (vm.getField(t.object, "uncaughtExceptionHandler") != null || thread.peek(thread.field("defaultUncaughtExceptionHandler").slot) != null || hasOwnHandler(t.object))) {
            t.dispatched = true;
            vm.invoke.push(t, thread.methods.get("dispatchUncaughtException(Ljava/lang/Throwable;)V"), new Object[] {t.object, e}, v -> { });
            return;
        }
        if (t.dispatched) {
            // What the handler itself throws: "any exception thrown by this method will be ignored by the Java Virtual
            // Machine" (Thread.UncaughtExceptionHandler). The thread ends; a real JVM prints a line and carries on.
            return;
        }
        t.uncaught = e;
    }

    /** Whether the program's own class of threads, or of a group the thread is in, says what is done with an uncaught exception. */
    private boolean hasOwnHandler(Obj thread) {
        if (!thread.klass.select("getUncaughtExceptionHandler", "()Ljava/lang/Thread$UncaughtExceptionHandler;").owner.name.equals("java/lang/Thread")) {
            return true;
        }
        for (Obj g = (Obj) vm.getField((Obj) vm.getField(thread, "holder"), "group"); g != null; g = (Obj) vm.getField(g, "parent")) {
            if (!g.klass.select("uncaughtException", "(Ljava/lang/Thread;Ljava/lang/Throwable;)V").owner.name.equals("java/lang/ThreadGroup")) {
                return true;
            }
        }
        return false;
    }
}

package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.ClassFacts.isGuest;
import static nz.rd.determino.internal.sandbox.Hooks.hook;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import nz.rd.determino.internal.host.HostUnsafe;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.Interpreter;

/**
 * The sites of a method's field and array-element accesses: each access the model sees becomes one hook, carrying
 * its site, in place of the instruction. With {@code Sandbox.pendingLoads}, it also keeps which plain loads of the
 * method being rewritten may be left pending, and resolves each before its window ends.
 */
final class FieldSites {
    private final RewriteContext ctx;
    private final Program program;
    private final Sites sites;
    private final ClassFacts facts;
    private final Surrogates copies;
    private final Crossings crossings;
    private final JdkCalls jdk;

    FieldSites(RewriteContext ctx, Surrogates copies, Crossings crossings, JdkCalls jdk) {
        this.ctx = ctx;
        this.program = ctx.program;
        this.sites = ctx.sites;
        this.facts = ctx.facts;
        this.copies = copies;
        this.crossings = crossings;
        this.jdk = jdk;
    }

    /** The loads of the method being rewritten that may be left pending ({@link PendingLoads}), and the site of each issued so. */
    private final Set<AbstractInsnNode> pendingCandidates = Collections.newSetFromMap(new IdentityHashMap<>());

    private final Map<AbstractInsnNode, Integer> issued = new IdentityHashMap<>();

    /**
     * Starts {@code m}: under {@code Sandbox.pendingLoads}, the loads it may leave pending, by the instruction each is
     * resolved before ({@link #resolvePending}); else none.
     */
    Map<AbstractInsnNode, List<PendingLoads.Window>> pendingWindows(ClassNode cn, MethodNode m) {
        Map<AbstractInsnNode, List<PendingLoads.Window>> resolveAt = new IdentityHashMap<>();
        pendingCandidates.clear();
        issued.clear();
        if (program.view(cn.name).pendingLoads()) {
            for (PendingLoads.Window w : PendingLoads.windows(m, this::plainGuestField)) {
                pendingCandidates.add(w.load());
                resolveAt
                        .computeIfAbsent(w.resolveBefore(), k -> new ArrayList<>())
                        .add(w);
            }
        }
        return resolveAt;
    }

    /**
     * Whether a field access is a plain one the model sees: a field of the program's (or a copy's) that is neither
     * volatile, nor final, nor of a sequentially consistent scope. As {@link #field} finds the field.
     */
    private boolean plainGuestField(FieldInsnNode f) {
        if (!isGuest(f.owner)) {
            return false;
        }
        String declaring = f.owner;
        Integer access = null;
        while (declaring != null
                && isGuest(declaring)
                && (access = facts.fieldsOf(declaring).get(f.name)) == null) {
            declaring = facts.superName(declaring);
        }
        return access != null
                && (access & (Opcodes.ACC_FINAL | Opcodes.ACC_VOLATILE)) == 0
                && !program.view(declaring).sequentialFields();
    }

    /**
     * Before {@code before}: each of {@code windows}' loads that was issued ({@link #issued}) is resolved, its local
     * replaced by what {@code MemoryRt.resolve*} gives (the value read now if the load was left pending, else the
     * same).
     */
    void resolvePending(MethodNode m, AbstractInsnNode before, List<PendingLoads.Window> windows) {
        if (!m.instructions.contains(before)) {
            return;
        }
        for (PendingLoads.Window w : windows) {
            Integer site = issued.get(w.load());
            if (site == null) {
                continue;
            }
            Type type = Type.getType(w.load().desc);
            String kind = kindOf(type);
            String t = kind.equals("A") ? "Ljava/lang/Object;" : kind;
            InsnList r = new InsnList();
            r.add(new VarInsnNode(type.getOpcode(Opcodes.ILOAD), w.store().var));
            r.add(new LdcInsnNode(site));
            r.add(hook(MemoryRt.class, "resolve" + kind, "(" + t + "I)" + t));
            narrowed(r, type);
            r.add(new VarInsnNode(type.getOpcode(Opcodes.ISTORE), w.store().var));
            m.instructions.insertBefore(before, r);
        }
    }

    /** A field hook's kind for {@code type}: {@code I} (every small integer), {@code J}, {@code F}, {@code D} or {@code A}. */
    private static String kindOf(Type type) {
        return switch (type.getSort()) {
            case Type.LONG -> "J";
            case Type.FLOAT -> "F";
            case Type.DOUBLE -> "D";
            case Type.OBJECT, Type.ARRAY -> "A";
            default -> "I";
        };
    }

    /** After a read hook: its value as {@code type} (a cast, or a small integer narrowed from the int the hook gives). */
    private static void narrowed(InsnList code, Type type) {
        switch (type.getSort()) {
            case Type.OBJECT, Type.ARRAY -> code.add(new TypeInsnNode(Opcodes.CHECKCAST, type.getInternalName()));
            case Type.BYTE -> code.add(new InsnNode(Opcodes.I2B));
            case Type.CHAR -> code.add(new InsnNode(Opcodes.I2C));
            case Type.SHORT -> code.add(new InsnNode(Opcodes.I2S));
            default -> {}
        }
    }

    /**
     * A static of an interface of the program's: read, and written by its initialiser, through {@link InterfacesRt},
     * as compiled code would keep the first run's value. No step: it is final.
     */
    private void ofInterface(MethodNode m, FieldInsnNode f) {
        String declaring = facts.declaring(f.owner, f.name, true);
        if (ctx.isSurrogate()
                || !isGuest(declaring)
                || declaring.startsWith(Program.SURROGATE)
                || !facts.isInterface(declaring)
                || !HostUnsafe.available()) {
            return;
        }
        boolean read = f.getOpcode() == Opcodes.GETSTATIC;
        if (!read && !ctx.initModelled()) {
            return; // Written by a <clinit> the JVM runs.
        }
        Type type = Type.getType(f.desc);
        InsnList code = interfaceStatic(read, f.owner, f.name, type);
        if (read) {
            if (ctx.castable(type) || facts.isInterface(type.getInternalName())) {
                narrowed(code, type);
            } else {
                // A cast this class may not make: the JVM's read, whose value compiled code may keep.
                program.classReuse.jvmReads(ctx.className(), declaring + "." + f.name);
                return;
            }
        }
        m.instructions.insert(f, code);
        m.instructions.remove(f);
    }

    /** The hook that reads or writes a static of an interface used through {@code owner} ({@link InterfacesRt}). */
    static InsnList interfaceStatic(boolean read, String owner, String name, Type type) {
        String kind =
                switch (type.getSort()) {
                    case Type.SHORT, Type.CHAR -> "S";
                    case Type.BYTE, Type.BOOLEAN -> "B";
                    default -> kindOf(type);
                };
        String t = kind.equals("A") ? "Ljava/lang/Object;" : kind.equals("S") || kind.equals("B") ? "I" : kind;
        InsnList code = new InsnList();
        code.add(new LdcInsnNode(Type.getObjectType(owner)));
        code.add(new LdcInsnNode(name));
        code.add(hook(
                InterfacesRt.class,
                (read ? "get" : "put") + kind,
                "(" + (read ? "" : t) + "Ljava/lang/Class;Ljava/lang/String;)" + (read ? t : "V")));
        return code;
    }

    /** The site the access became, or -1 if it was left alone. */
    int field(MethodNode m, FieldInsnNode f, boolean isStatic, String where, int ordinal) {
        if (f.owner.equals("java/lang/System")
                && (f.name.equals("out") || f.name.equals("err"))
                && f.getOpcode() == Opcodes.GETSTATIC) {
            if (program.hasSurrogate("java/io/PrintStream")) {
                // PrintStream is inside: System.out is one of the run's own, whose monitor the program can hold.
                InsnList out = new InsnList();
                out.add(hook(ProcessRt.class, "outInside", "()Ljava/lang/Object;"));
                out.add(new TypeInsnNode(Opcodes.CHECKCAST, Program.SURROGATE + "java/io/PrintStream"));
                m.instructions.insert(f, out);
                m.instructions.remove(f);
                return -1;
            }
            // The run's output, or what the program set with System.setOut or setErr (JvmGlobals).
            m.instructions.set(
                    f,
                    new MethodInsnNode(
                            Opcodes.INVOKESTATIC, HostCalls.GLOBALS, f.name, "()Ljava/io/PrintStream;", false));
            return -1;
        }
        if (f.owner.equals("java/lang/System")
                && f.name.equals("in")
                && f.getOpcode() == Opcodes.GETSTATIC
                && f.desc.equals("Ljava/io/InputStream;")) {
            // Empty, or what the program set with System.setIn: never the host's standard input.
            m.instructions.set(
                    f,
                    new MethodInsnNode(
                            Opcodes.INVOKESTATIC, HostCalls.GLOBALS, "in", "()Ljava/io/InputStream;", false));
            return -1;
        }
        if (!isGuest(f.owner)) {
            if (ctx.isSurrogate() && !f.owner.startsWith("[")) {
                // A field of a JDK class left outside that only its own package may touch (AbstractStringBuilder
                // reading String.COMPACT_STRINGS): the copy had that access, and is linked to it.
                copies.bridgeField(m, f, f.owner);
            }
            return -1;
        }
        String declaring = f.owner;
        Integer access = null;
        while (declaring != null
                && isGuest(declaring)
                && (access = facts.fieldsOf(declaring).get(f.name)) == null) {
            declaring = facts.superName(declaring);
        }
        if (access == null && declaring != null && ctx.isSurrogate() && copies.bridgeField(m, f, declaring)) {
            return -1;
        }
        boolean isFinal = access != null && (access & Opcodes.ACC_FINAL) != 0;
        // In a class that one of the program's own loaders defined, another class's name says nothing: that loader may
        // have a class of its own by that name. Which it is, the JVM says as it runs (MemoryRt.linked).
        boolean linked = ctx.isDefined()
                && !(isFinal && isStatic)
                && (access == null
                        ? declaring == null || !declaring.startsWith(Program.SURROGATE)
                        : !declaring.equals(ctx.className()) && !declaring.startsWith(Program.SURROGATE));
        if (linked && access == null) {
            declaring = f.owner;
            access = 0;
        }
        if (access == null || isFinal && isStatic) {
            // A static final is written by its class's initialiser, whose lock publishes it.
            if (isStatic) {
                ofInterface(m, f);
            }
            return -1;
        }
        if (!declaring.startsWith(Program.SURROGATE) && !program.view(declaring).steppedInside()) {
            // A field of a program class not stepped inside (steps=AT_CALLS): not a location, from anywhere. Its
            // class's code reads and writes it as the JVM does, the call into it being the step.
            if ((access & Opcodes.ACC_VOLATILE) != 0) {
                jdk.librarysVolatile(m, f, declaring, where);
            }
            return -1;
        }
        Type type = Type.getType(f.desc);
        boolean read = f.getOpcode() == Opcodes.GETFIELD || f.getOpcode() == Opcodes.GETSTATIC;
        // The hook hands back an Object, cast to the field's type (Casts). An interface needs no cast: the verifier
        // takes
        // any object for one. Where there is no cast (a JDK class closed to the sandbox, a class of the program's own
        // loader), the field is read by the JVM, after a step of its own; a copy's is left alone, unseen.
        AbstractInsnNode cast = read && kindOf(type).equals("A") ? Casts.to(ctx, type) : null;
        boolean stepOnly =
                read && kindOf(type).equals("A") && cast == null && !facts.isInterface(type.getInternalName());
        if (stepOnly && (isFinal || ctx.isSurrogate())) {
            return -1;
        }
        // A field of a sequentially consistent scope (Sandbox.memoryModel(scope, SEQUENTIAL)) is accessed as a volatile
        // one.
        boolean isVolatile = (access & Opcodes.ACC_VOLATILE) != 0
                || !isFinal && program.view(declaring).sequentialFields();
        int site = sites.field(
                linked ? Sites.unlinked(declaring, ctx.ownerName(ctx.className())) : ctx.ownerName(declaring),
                f.name,
                isStatic,
                isVolatile,
                isFinal,
                isFinal && facts.letsThisOut(declaring),
                where,
                ordinal,
                ctx.className());
        if (stepOnly) {
            InsnList before = new InsnList();
            before.add(new InsnNode(isStatic ? Opcodes.ACONST_NULL : Opcodes.DUP));
            site(before, site, linked, f);
            before.add(hook(MemoryRt.class, "getStep", "(Ljava/lang/Object;I)V"));
            m.instructions.insertBefore(f, before);
            return site;
        }
        if (isFinal && f.getOpcode() == Opcodes.PUTFIELD) {
            // The JVM's own write (only a constructor may make it, and nothing else can, records' included), then
            // the model is told: the value goes to a fresh local while the object is duplicated under it.
            int local = m.maxLocals;
            m.maxLocals += type.getSize();
            InsnList before = new InsnList();
            before.add(new VarInsnNode(type.getOpcode(Opcodes.ISTORE), local));
            before.add(new InsnNode(Opcodes.DUP));
            before.add(new LdcInsnNode(site));
            before.add(hook(
                    MemoryRt.class,
                    "finalWriting",
                    "(Ljava/lang/Object;I)V")); // The step, before the write: an escaped reference can be read first.
            before.add(new InsnNode(Opcodes.DUP));
            before.add(new VarInsnNode(type.getOpcode(Opcodes.ILOAD), local));
            m.instructions.insertBefore(f, before);
            InsnList after = new InsnList();
            after.add(new LdcInsnNode(site));
            after.add(hook(MemoryRt.class, "finalWritten", "(Ljava/lang/Object;I)V"));
            m.instructions.insert(f, after);
            return site;
        }
        String kind = kindOf(type);
        String t = kind.equals("A") ? "Ljava/lang/Object;" : kind;
        // Sandbox.pendingLoads: a load that may be left pending is issued here and resolved later (resolvePending).
        boolean issue =
                read && !linked && ctx.castable(type) && !isVolatile && !isFinal && pendingCandidates.contains(f);
        if (issue) {
            issued.put(f, site);
        }
        InsnList code = new InsnList();
        site(code, site, linked, f);
        code.add(hook(
                MemoryRt.class,
                (read ? issue ? "issue" : "get" : "put") + (isStatic ? "Static" : "") + kind,
                "(" + (isStatic ? "" : "Ljava/lang/Object;") + (read ? "" : t) + "I)" + (read ? t : "V")));
        if (cast != null) {
            code.add(cast);
        } else if (read) {
            switch (type.getSort()) { // The hook hands every small integer back as an int.
                case Type.BYTE -> code.add(new InsnNode(Opcodes.I2B));
                case Type.CHAR -> code.add(new InsnNode(Opcodes.I2C));
                case Type.SHORT -> code.add(new InsnNode(Opcodes.I2S));
                default -> {}
            }
        }
        if (!read) {
            crossings.storedForOutside(code, declaring);
        }
        m.instructions.insert(f, code);
        m.instructions.remove(f);
        return site;
    }

    /** Pushes a site's id; for one to be linked, the id of the site it is once its class is known. */
    private static void site(InsnList code, int site, boolean linked, FieldInsnNode f) {
        code.add(new LdcInsnNode(site));
        if (linked) {
            code.add(new LdcInsnNode(Type.getObjectType(f.owner)));
            code.add(hook(MemoryRt.class, "linked", "(ILjava/lang/Class;)I"));
        }
    }

    /**
     * An element load or store. {@code AALOAD}'s result is cast back to the array's element type where the
     * analysis knows it; where it doesn't, the instruction stays, bracketed by the step before it (so the load is
     * memory's, and a memory model can't make it stale). Returns its site.
     */
    int element(MethodNode m, AbstractInsnNode insn, Type elementType, String where, int ordinal) {
        int op = insn.getOpcode();
        int site = sites.field("[]", "[]", false, false, where, ordinal, ctx.className());
        InsnList code = new InsnList();
        // None if the analysis doesn't know the type, or it is the JDK's and closed to the sandbox.
        AbstractInsnNode cast = elementType == null ? null : Casts.to(ctx, elementType);
        if (op == Opcodes.AALOAD && cast == null) {
            code.add(new InsnNode(Opcodes.DUP2));
            code.add(new LdcInsnNode(site));
            code.add(hook(MemoryRt.class, "aloadStep", "(Ljava/lang/Object;II)V"));
            m.instructions.insertBefore(insn, code);
            return site;
        }
        code.add(new LdcInsnNode(site));
        switch (op) {
            case Opcodes.IALOAD, Opcodes.CALOAD, Opcodes.SALOAD -> code.add(
                    hook(MemoryRt.class, "aloadI", "(Ljava/lang/Object;II)I"));
            case Opcodes.BALOAD -> code.add(hook(MemoryRt.class, "aloadB", "(Ljava/lang/Object;II)I"));
            case Opcodes.LALOAD -> code.add(hook(MemoryRt.class, "aloadJ", "(Ljava/lang/Object;II)J"));
            case Opcodes.FALOAD -> code.add(hook(MemoryRt.class, "aloadF", "(Ljava/lang/Object;II)F"));
            case Opcodes.DALOAD -> code.add(hook(MemoryRt.class, "aloadD", "(Ljava/lang/Object;II)D"));
            case Opcodes.AALOAD -> {
                code.add(hook(MemoryRt.class, "aloadA", "(Ljava/lang/Object;II)Ljava/lang/Object;"));
                code.add(cast);
            }
            case Opcodes.IASTORE, Opcodes.BASTORE, Opcodes.CASTORE, Opcodes.SASTORE -> code.add(
                    hook(MemoryRt.class, "astoreI", "(Ljava/lang/Object;III)V"));
            case Opcodes.LASTORE -> code.add(hook(MemoryRt.class, "astoreJ", "(Ljava/lang/Object;IJI)V"));
            case Opcodes.FASTORE -> code.add(hook(MemoryRt.class, "astoreF", "(Ljava/lang/Object;IFI)V"));
            case Opcodes.DASTORE -> code.add(hook(MemoryRt.class, "astoreD", "(Ljava/lang/Object;IDI)V"));
            case Opcodes.AASTORE -> code.add(
                    hook(MemoryRt.class, "astoreA", "(Ljava/lang/Object;ILjava/lang/Object;I)V"));
            default -> throw new IllegalArgumentException("not an element access: " + op);
        }
        if (op == Opcodes.CALOAD) {
            code.add(new InsnNode(Opcodes.I2C));
        } else if (op == Opcodes.SALOAD) {
            code.add(new InsnNode(Opcodes.I2S));
        }
        m.instructions.insert(insn, code);
        m.instructions.remove(insn);
        return site;
    }

    /**
     * For each {@code AALOAD}, its array's element type where every path agrees on the array's type (from a field's,
     * a method's or a local's declaration, or the instruction that made it); absent where they don't.
     */
    static Map<AbstractInsnNode, Type> elementTypes(ClassNode cn, MethodNode m) {
        Map<AbstractInsnNode, Type> out = new IdentityHashMap<>();
        boolean any = false;
        for (AbstractInsnNode insn : m.instructions) {
            any |= insn.getOpcode() == Opcodes.AALOAD;
        }
        if (!any) {
            return out;
        }
        Frame<BasicValue>[] frames;
        try {
            frames = new Analyzer<>(new Typed()).analyze(cn.name, m);
        } catch (AnalyzerException | RuntimeException e) {
            return out;
        }
        AbstractInsnNode[] insns = m.instructions.toArray();
        for (int i = 0; i < insns.length; i++) {
            if (insns[i].getOpcode() == Opcodes.AALOAD && frames[i] != null) {
                Type array = frames[i].getStack(frames[i].getStackSize() - 2).getType();
                if (array != null && array.getSort() == Type.ARRAY) {
                    out.put(insns[i], Type.getType(array.getDescriptor().substring(1)));
                }
            }
        }
        return out;
    }

    /**
     * The writes of constructor {@code m} to fields of {@code this} before {@code this(..)} or {@code super(..)} is
     * called: {@code this$0}, {@code val$x}, and since Java 25 what a program writes there. The JVM lets no field of it
     * be read then, and no other class's code see it.
     */
    static Set<AbstractInsnNode> writesToThisBeforeItsConstructor(ClassNode cn, MethodNode m) {
        Set<AbstractInsnNode> writes = Collections.newSetFromMap(new IdentityHashMap<>());
        for (AbstractInsnNode insn : m.instructions) {
            if (insn.getOpcode() == Opcodes.PUTFIELD && ((FieldInsnNode) insn).owner.equals(cn.name)) {
                writes.add(insn);
            }
        }
        if (writes.isEmpty()) {
            return writes;
        }
        Frame<BasicValue>[] frames;
        int maxStack = m.maxStack, maxLocals = m.maxLocals;
        try {
            m.maxStack += 8; // What has been put in before this may push more than the class file says.
            m.maxLocals += 4;
            frames = new Analyzer<>(new ThisUnmade()) {
                @Override
                protected Frame<BasicValue> newFrame(int locals, int stack) {
                    return new UntilMade(locals, stack);
                }

                @Override
                protected Frame<BasicValue> newFrame(Frame<? extends BasicValue> frame) {
                    return new UntilMade(frame);
                }
            }.analyze(cn.name, m);
        } catch (AnalyzerException e) {
            throw new IllegalStateException("can't follow a constructor of " + cn.name, e);
        } finally {
            m.maxStack = maxStack;
            m.maxLocals = maxLocals;
        }
        AbstractInsnNode[] insns = m.instructions.toArray();
        for (int i = 0; i < insns.length; i++) {
            if (writes.contains(insns[i])
                    && (frames[i] == null || frames[i].getStack(frames[i].getStackSize() - 2) != ThisUnmade.THIS)) {
                writes.remove(insns[i]);
            }
        }
        return writes;
    }

    /** ASM's basic interpreter, telling a constructor's {@code this} from the rest until its own constructor is called. */
    private static final class ThisUnmade extends BasicInterpreter {
        static final BasicValue THIS = new BasicValue(Type.getObjectType("this"));

        ThisUnmade() {
            super(Opcodes.ASM9);
        }

        @Override
        public BasicValue newParameterValue(boolean instance, int local, Type type) {
            return instance && local == 0 ? THIS : super.newParameterValue(instance, local, type);
        }
    }

    /** What {@link ThisUnmade} knows at an instruction: after {@code this}'s own constructor it is a reference like any other. */
    private static final class UntilMade extends Frame<BasicValue> {
        UntilMade(int locals, int stack) {
            super(locals, stack);
        }

        UntilMade(Frame<? extends BasicValue> frame) {
            super(frame);
        }

        @Override
        public void execute(AbstractInsnNode insn, Interpreter<BasicValue> interpreter) throws AnalyzerException {
            boolean made = insn instanceof MethodInsnNode call
                    && call.name.equals("<init>")
                    && getStack(getStackSize() - 1 - Type.getArgumentTypes(call.desc).length) == ThisUnmade.THIS;
            super.execute(insn, interpreter);
            if (made) {
                for (int i = 0; i < getLocals(); i++) {
                    if (getLocal(i) == ThisUnmade.THIS) {
                        setLocal(i, BasicValue.REFERENCE_VALUE);
                    }
                }
                for (int i = 0; i < getStackSize(); i++) {
                    if (getStack(i) == ThisUnmade.THIS) {
                        setStack(i, BasicValue.REFERENCE_VALUE);
                    }
                }
            }
        }
    }

    /** ASM's basic interpreter, keeping reference types (as declared) until two paths disagree. */
    private static final class Typed extends BasicInterpreter {
        Typed() {
            super(Opcodes.ASM9);
        }

        @Override
        public BasicValue newValue(Type type) {
            if (type != null && (type.getSort() == Type.OBJECT || type.getSort() == Type.ARRAY)) {
                return new BasicValue(type);
            }
            return super.newValue(type);
        }

        @Override
        public BasicValue binaryOperation(AbstractInsnNode insn, BasicValue array, BasicValue index)
                throws AnalyzerException {
            if (insn.getOpcode() == Opcodes.AALOAD
                    && array.getType() != null
                    && array.getType().getSort() == Type.ARRAY) {
                return newValue(Type.getType(array.getType().getDescriptor().substring(1)));
            }
            return super.binaryOperation(insn, array, index);
        }

        @Override
        public BasicValue merge(BasicValue a, BasicValue b) {
            if (!a.equals(b) && a.isReference() && b.isReference()) {
                return BasicValue.REFERENCE_VALUE;
            }
            return super.merge(a, b);
        }
    }
}

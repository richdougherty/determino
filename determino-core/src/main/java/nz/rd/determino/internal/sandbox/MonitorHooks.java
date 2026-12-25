package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.ClassFacts.isGuest;
import static nz.rd.determino.internal.sandbox.Hooks.hook;
import static nz.rd.determino.internal.sandbox.Hooks.wrap;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

/**
 * Monitors: each {@code monitorenter} and {@code monitorexit} becomes a hook, and a synchronized method takes and
 * leaves its monitor in hooks around its body. The monitors HotSpot's C2 may remove get hooks of their own, found on
 * the method as written: a lock on an object that never escapes the method (elided), and an exit followed straight
 * away by an enter on the same object (coarsened), for the run to decide when the compiler layer is on.
 */
final class MonitorHooks {
    private final RewriteContext ctx;
    private final Program program;
    private final Sites sites;
    private final ClassFacts facts;

    MonitorHooks(RewriteContext ctx) {
        this.ctx = ctx;
        this.program = ctx.program;
        this.sites = ctx.sites;
        this.facts = ctx.facts;
    }

    /**
     * {@code monitorenter} or {@code monitorexit} as its hook: the one {@link #monitorHooks} found for it, else the
     * plain one.
     */
    void monitor(MethodNode m, AbstractInsnNode insn, Map<AbstractInsnNode, String> monitorHooks) {
        String hook = monitorHooks.getOrDefault(
                insn, insn.getOpcode() == Opcodes.MONITORENTER ? "monitorEnter" : "monitorExit");
        if (hook.endsWith("Unshared") || hook.equals("monitorExitCoarsenable")) {
            // What the compiler does to a lock is decided by the class the block is in
            // (Sandbox.lockElision(scope)).
            m.instructions.insertBefore(insn, new LdcInsnNode(sites.codeId(ctx.className())));
            m.instructions.set(insn, hook(MonitorsRt.class, hook, "(Ljava/lang/Object;I)V"));
        } else {
            m.instructions.set(insn, hook(MonitorsRt.class, hook, "(Ljava/lang/Object;)V"));
        }
    }

    /** A synchronized method: no longer one, its monitor taken by a hook on entry and left on every way out. */
    void synchronizedMethod(ClassNode cn, MethodNode m) {
        m.access &= ~Opcodes.ACC_SYNCHRONIZED;
        boolean isStatic = (m.access & Opcodes.ACC_STATIC) != 0;
        wrap(cn, m, !isStatic, () -> lockAnd(cn, isStatic, "monitorEnter"), () -> lockAnd(cn, isStatic, "monitorExit"));
    }

    /**
     * The instructions before which {@code coarsenedEnd} goes, from {@link #monitorHooks} on the method being
     * rewritten: each the first real instruction at or after a place a coarsened path leaves, so that a jump there
     * runs it too. Taken once: the list is empty again afterwards.
     */
    Set<AbstractInsnNode> takeCoarsenedEnds() {
        Set<AbstractInsnNode> coarsenedEnd = Collections.newSetFromMap(new IdentityHashMap<>());
        for (AbstractInsnNode at : coarsenedEnds) {
            while (at != null && at.getOpcode() < 0) {
                at = at.getNext();
            }
            if (at != null) {
                coarsenedEnd.add(at);
            }
        }
        coarsenedEnds.clear();
        return coarsenedEnd;
    }

    /**
     * The monitor instructions C2 may remove, with the hook each gets instead of {@code monitorEnter} or
     * {@code monitorExit} (the run decides, with the compiler layer on): those on an object or array made in the method
     * that never escapes it (escape analysis elides the lock: {@code monitorEnterUnshared}), its constructor one C2
     * inlines that keeps {@code this} to itself ({@link #constructorKeepsThis}), used only to lock, to read and write
     * its fields or elements, and to be copied between locals; and an
     * exit followed by an enter on the same {@code this} or parameter, with nothing between but what C2 can move into a
     * lock: plain accesses, locals, jumps and arithmetic that can't throw (lock coarsening: {@code monitorExitCoarsenable}, {@code monitorEnterCoarsenable}).
     */
    Map<AbstractInsnNode, String> monitorHooks(ClassNode cn, MethodNode m) {
        Map<AbstractInsnNode, String> out = new IdentityHashMap<>();
        AbstractInsnNode[] insns = m.instructions.toArray();
        boolean any = false;
        for (AbstractInsnNode i : insns) {
            any |= i.getOpcode() == Opcodes.MONITORENTER;
        }
        if (!any) {
            return out;
        }
        Frame<SourceValue>[] frames;
        try {
            // References only: what is followed here is an object made here, and a primitive never holds one.
            frames = new Analyzer<>(new ReferenceSources()).analyze(cn.name, m);
        } catch (AnalyzerException | RuntimeException e) {
            return out; // Nothing found: every monitor is kept.
        }
        Map<AbstractInsnNode, Integer> index = new IdentityHashMap<>();
        for (int i = 0; i < insns.length; i++) {
            index.put(insns[i], i);
        }
        // Elision: each object or array made here, with every instruction its value flows through.
        for (int n = 0; n < insns.length; n++) {
            int made = insns[n].getOpcode();
            if (made != Opcodes.NEW && made != Opcodes.NEWARRAY && made != Opcodes.ANEWARRAY) {
                continue;
            }
            Set<AbstractInsnNode> flows = Collections.newSetFromMap(new IdentityHashMap<>());
            flows.add(insns[n]);
            boolean mixed = false; // A copy that may be this object or another (a merge): not followed, so kept.
            for (boolean grew = true; grew; ) {
                grew = false;
                for (int i = 0; i < insns.length; i++) {
                    var f = frames[i];
                    if (f == null || flows.contains(insns[i])) {
                        continue;
                    }
                    int op = insns[i].getOpcode();
                    var copied = op == Opcodes.ALOAD
                            ? f.getLocal(((VarInsnNode) insns[i]).var)
                            : (op == Opcodes.DUP || op == Opcodes.ASTORE) && f.getStackSize() > 0
                                    ? f.getStack(f.getStackSize() - 1)
                                    : null;
                    if (copied != null && touches(copied, flows)) {
                        mixed |= !flows.containsAll(copied.insns);
                        flows.add(insns[i]);
                        grew = true;
                    }
                }
            }
            List<AbstractInsnNode> monitors = new ArrayList<>();
            boolean escapes = mixed;
            for (int i = 0; i < insns.length && !escapes; i++) {
                var f = frames[i];
                if (f == null) {
                    continue;
                }
                int op = insns[i].getOpcode();
                for (int k = 0; k < f.getStackSize() && !escapes; k++) {
                    var v = f.getStack(k);
                    if (!touches(v, flows)) {
                        continue;
                    }
                    boolean top = k == f.getStackSize() - 1;
                    if ((op == Opcodes.MONITORENTER || op == Opcodes.MONITOREXIT) && top) {
                        escapes = !flows.containsAll(v.insns); // Locked as this object or another: kept.
                        monitors.add(insns[i]);
                    } else if (op == Opcodes.INVOKESPECIAL
                            && ((MethodInsnNode) insns[i]).name.equals("<init>")
                            && k
                                    == f.getStackSize()
                                            - 1
                                            - Type.getArgumentTypes(((MethodInsnNode) insns[i]).desc).length) {
                        // Its constructor: inlined, so its stores are to an object nobody else has, unless it lets
                        // this go somewhere.
                        MethodInsnNode c = (MethodInsnNode) insns[i];
                        escapes = !flows.containsAll(v.insns) || !constructorKeepsThis(c.owner, c.desc, 0);
                    } else if (top && (op == Opcodes.GETFIELD || op == Opcodes.ARRAYLENGTH)) {
                        // Read from: a field or an array's length, scalar replaced.
                    } else if (!(op == Opcodes.DUP
                            || op == Opcodes.ASTORE
                            || op == Opcodes.POP
                            || op < 0
                            || leavesTheStack(op)
                            || below(insns[i], k, f.getStackSize())
                            || !top
                                    && op != Opcodes.INVOKESPECIAL
                                    && op != Opcodes.DUP_X1
                                    && op != Opcodes.DUP_X2
                                    && op != Opcodes.DUP2
                                    && op != Opcodes.DUP2_X1
                                    && op != Opcodes.DUP2_X2
                                    && op != Opcodes.SWAP
                                    && op < Opcodes.INVOKEVIRTUAL)) {
                        escapes =
                                true; // Passed to a call, stored in a field or an array, returned, thrown, compared...
                    }
                }
            }
            if (!escapes) {
                for (AbstractInsnNode i : monitors) {
                    out.put(i, i.getOpcode() == Opcodes.MONITORENTER ? "monitorEnterUnshared" : "monitorExitUnshared");
                }
            }
        }
        // Coarsening: an exit, then on to an enter on the same this or parameter, with nothing between that C2 can't
        // move into a lock region (plain accesses through this or the monitor's object, locals, arithmetic that can't
        // throw), following jumps and either way at a branch (a loop's next iteration): the other way gets a
        // coarsenedEnd, which lets the monitor go if it was kept.
        for (int x = 0; x < insns.length; x++) {
            if (insns[x].getOpcode() != Opcodes.MONITOREXIT || frames[x] == null || out.containsKey(insns[x])) {
                continue;
            }
            Object locked = origin(frames[x].getStack(frames[x].getStackSize() - 1), frames, index, m, 0);
            if (locked == null) {
                continue;
            }
            List<AbstractInsnNode> away = new ArrayList<>();
            AbstractInsnNode enter =
                    coarsenable(cn, m, insns[x].getNext(), locked, frames, index, out, away, new int[] {64});
            if (enter != null) {
                out.put(insns[x], "monitorExitCoarsenable");
                out.put(enter, "monitorEnterCoarsenable");
                coarsenedEnds.addAll(away);
            }
        }
        return out;
    }

    /** Instructions before which {@code coarsenedEnd} goes, found by {@link #monitorHooks} and inserted in the method's rewrite. */
    private final List<AbstractInsnNode> coarsenedEnds = new ArrayList<>();

    /**
     * The {@code monitorenter} on {@code locked} that the path from {@code next} reaches with nothing between that
     * keeps C2 from coarsening the two blocks, or null; the instructions where the path's branches go the other way
     * are added to {@code away}. {@code budget}: instructions left to look at.
     */
    private AbstractInsnNode coarsenable(
            ClassNode cn,
            MethodNode m,
            AbstractInsnNode next,
            Object locked,
            Frame<SourceValue>[] frames,
            Map<AbstractInsnNode, Integer> index,
            Map<AbstractInsnNode, String> out,
            List<AbstractInsnNode> away,
            int[] budget) {
        Set<AbstractInsnNode> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        while (next != null && budget[0]-- > 0 && visited.add(next)) {
            int op = next.getOpcode();
            var f = frames[index.get(next)];
            if (op == Opcodes.MONITORENTER) {
                return f != null
                                && !out.containsKey(next)
                                && locked.equals(origin(f.getStack(f.getStackSize() - 1), frames, index, m, 0))
                        ? next
                        : null;
            } else if (op == Opcodes.GOTO) {
                next = ((JumpInsnNode) next).label;
            } else if (next instanceof JumpInsnNode jump && op != Opcodes.JSR) {
                // A branch on what the thread has: the next block one way, the end of the coarsening the other.
                List<AbstractInsnNode> one = new ArrayList<>();
                AbstractInsnNode found = coarsenable(cn, m, next.getNext(), locked, frames, index, out, one, budget);
                if (found != null) {
                    away.addAll(one);
                    away.add(jump.label);
                    return found;
                }
                one.clear();
                found = coarsenable(cn, m, jump.label, locked, frames, index, out, one, budget);
                if (found != null) {
                    away.addAll(one);
                    away.add(next.getNext());
                }
                return found;
            } else if (op < 0
                    || op == Opcodes.NOP
                    || leavesTheStack(op) && op != Opcodes.NEW && op != Opcodes.GETSTATIC
                    || op >= Opcodes.ISTORE && op <= Opcodes.ASTORE
                    || op == Opcodes.DUP
                    || op == Opcodes.POP
                    || op >= Opcodes.IADD && op <= Opcodes.DMUL
                    || op >= Opcodes.INEG
                            && op <= Opcodes.I2S
                            && op != Opcodes.IDIV
                            && op != Opcodes.LDIV
                            && op != Opcodes.IREM
                            && op != Opcodes.LREM
                    || op >= Opcodes.LCMP && op <= Opcodes.DCMPG) {
                next = next.getNext(); // A label, a local, a constant, arithmetic that can't throw.
            } else if ((op == Opcodes.GETFIELD || op == Opcodes.PUTFIELD)
                    && f != null
                    && plainField((FieldInsnNode) next)) {
                // A plain access through this or the monitor's object (neither null): C2 moves it into the region.
                Object receiver =
                        origin(f.getStack(f.getStackSize() - (op == Opcodes.GETFIELD ? 1 : 2)), frames, index, m, 0);
                if (receiver == null
                        || !(receiver.equals(locked)
                                || receiver.equals("parameter 0") && (m.access & Opcodes.ACC_STATIC) == 0)) {
                    return null;
                }
                next = next.getNext();
            } else if ((op == Opcodes.GETSTATIC || op == Opcodes.PUTSTATIC)
                    && ((FieldInsnNode) next).owner.equals(cn.name)
                    && plainField((FieldInsnNode) next)) {
                next = next.getNext(); // A plain static of the class itself, initialised already.
            } else {
                return null;
            }
        }
        return null;
    }

    /** Whether a field is a plain one (not volatile) of the program's, as its class declares it. */
    private boolean plainField(FieldInsnNode f) {
        if (!isGuest(f.owner)) {
            return false;
        }
        Integer access = facts.fieldsOf(f.owner).get(f.name);
        return access != null && (access & Opcodes.ACC_VOLATILE) == 0;
    }

    /** Whether the stack value at {@code k} (of {@code size}) lies below what a call takes: the call doesn't see it. */
    private static boolean below(AbstractInsnNode insn, int k, int size) {
        String desc = insn instanceof MethodInsnNode call
                ? call.desc
                : insn instanceof InvokeDynamicInsnNode indy ? indy.desc : null;
        if (desc == null) {
            return false;
        }
        int taken = Type.getArgumentTypes(desc).length
                + (insn.getOpcode() == Opcodes.INVOKESTATIC || insn.getOpcode() == Opcodes.INVOKEDYNAMIC ? 0 : 1);
        return k < size - taken;
    }

    /** Whether an instruction only pushes (a constant, a local, a static, a new object) or touches no operand: what was on the stack stays. */
    private static boolean leavesTheStack(int op) {
        return op >= Opcodes.ACONST_NULL && op <= Opcodes.ALOAD
                || op == Opcodes.GETSTATIC
                || op == Opcodes.NEW
                || op == Opcodes.IINC
                || op == Opcodes.GOTO
                || op == Opcodes.NOP;
    }

    /** Bytecode instructions in a constructor C2 inlines at a hot call (its FreqInlineSize is 325 bytes; most take 1 to 3). */
    private static final int INLINED_CONSTRUCTOR = 100;

    private final Map<String, Boolean> constructorsKeepingThis = new HashMap<>();

    /**
     * Whether a constructor of a class of the program (or {@code Object}'s) is one C2 inlines, after which escape
     * analysis sees that {@code this} doesn't escape it: small, with {@code this} only read and written through, passed
     * to its superclass's constructor (itself such a one), and copied between locals; never stored, passed to another
     * call, returned, thrown or locked. A JDK class's other than {@code Object}'s isn't looked into: false.
     */
    private boolean constructorKeepsThis(String owner, String desc, int depth) {
        if (owner.equals("java/lang/Object")) {
            return desc.equals("()V");
        }
        if (depth > 8 || !isGuest(owner) || owner.startsWith(Program.SURROGATE)) {
            return false;
        }
        String key = owner + "." + desc;
        Boolean known = constructorsKeepingThis.get(key);
        if (known != null) {
            return known;
        }
        constructorsKeepingThis.put(key, false); // While it is looked into: a constructor calling itself keeps nothing.
        boolean keeps = false;
        try {
            byte[] bytes = program.classFile(owner);
            if (bytes != null) {
                ClassNode c = new ClassNode();
                new ClassReader(bytes).accept(c, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                for (MethodNode init : c.methods) {
                    if (init.name.equals("<init>") && init.desc.equals(desc)) {
                        keeps = keepsThis(c, init, depth);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        constructorsKeepingThis.put(key, keeps);
        return keeps;
    }

    private boolean keepsThis(ClassNode c, MethodNode init, int depth) {
        AbstractInsnNode[] insns = init.instructions.toArray();
        int size = 0;
        for (AbstractInsnNode i : insns) {
            size += i.getOpcode() >= 0 ? 1 : 0;
            if (i.getOpcode() == Opcodes.MONITORENTER || i.getOpcode() == Opcodes.MONITOREXIT) {
                return false;
            }
        }
        if (size > INLINED_CONSTRUCTOR || init.tryCatchBlocks != null && !init.tryCatchBlocks.isEmpty()) {
            return false;
        }
        Frame<SourceValue>[] frames;
        try {
            frames = new Analyzer<>(new SourceInterpreter()).analyze(c.name, init);
        } catch (AnalyzerException | RuntimeException e) {
            return false;
        }
        // What holds this: every load of the first local (never assigned here), and what copies it.
        Set<AbstractInsnNode> flows = Collections.newSetFromMap(new IdentityHashMap<>());
        for (AbstractInsnNode i : insns) {
            if (i instanceof VarInsnNode v && v.var == 0) {
                if (v.getOpcode() != Opcodes.ALOAD) {
                    return false;
                }
                flows.add(i);
            }
        }
        for (boolean grew = true; grew; ) {
            grew = false;
            for (int i = 0; i < insns.length; i++) {
                var f = frames[i];
                if (f == null || flows.contains(insns[i])) {
                    continue;
                }
                int op = insns[i].getOpcode();
                boolean from = op == Opcodes.ALOAD
                        ? touches(f.getLocal(((VarInsnNode) insns[i]).var), flows)
                        : (op == Opcodes.DUP || op == Opcodes.ASTORE)
                                && f.getStackSize() > 0
                                && touches(f.getStack(f.getStackSize() - 1), flows);
                if (from) {
                    flows.add(insns[i]);
                    grew = true;
                }
            }
        }
        for (int i = 0; i < insns.length; i++) {
            var f = frames[i];
            if (f == null) {
                continue;
            }
            int op = insns[i].getOpcode();
            for (int k = 0; k < f.getStackSize(); k++) {
                if (!touches(f.getStack(k), flows)) {
                    continue;
                }
                boolean top = k == f.getStackSize() - 1;
                if (op == Opcodes.INVOKESPECIAL
                        && insns[i] instanceof MethodInsnNode call
                        && call.name.equals("<init>")
                        && k == f.getStackSize() - 1 - Type.getArgumentTypes(call.desc).length) {
                    if (!(call.owner.equals(c.superName) || call.owner.equals(c.name))
                            || !constructorKeepsThis(call.owner, call.desc, depth + 1)) {
                        return false;
                    }
                } else if (top && op == Opcodes.GETFIELD || op == Opcodes.PUTFIELD && k == f.getStackSize() - 2) {
                    // Through it: a field of its own.
                } else if (!(op == Opcodes.DUP
                        || op == Opcodes.ASTORE
                        || op == Opcodes.POP
                        || op < 0
                        || leavesTheStack(op)
                        || below(insns[i], k, f.getStackSize())
                        || !top
                                && op != Opcodes.INVOKESPECIAL
                                && op != Opcodes.DUP_X1
                                && op != Opcodes.DUP_X2
                                && op != Opcodes.DUP2
                                && op != Opcodes.DUP2_X1
                                && op != Opcodes.DUP2_X2
                                && op != Opcodes.SWAP
                                && op < Opcodes.INVOKEVIRTUAL)) {
                    return false; // Stored, passed to a call, returned, thrown, compared...
                }
            }
        }
        return true;
    }

    private static boolean touches(SourceValue v, Set<AbstractInsnNode> flows) {
        for (AbstractInsnNode p : v.insns) {
            if (flows.contains(p)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Which object a reference is, as far as the method tells: {@code this} or a parameter never assigned in it (its
     * slot), followed through copies and locals that only ever hold it; else null.
     */
    private static Object origin(
            SourceValue v, Frame<SourceValue>[] frames, Map<AbstractInsnNode, Integer> index, MethodNode m, int depth) {
        if (v.insns.size() != 1 || depth > 8) {
            return null;
        }
        AbstractInsnNode p = v.insns.iterator().next();
        if (p instanceof ReferenceSources.Given parameter) {
            if (parameter.slot < 0) {
                return null; // A caught exception.
            }
            for (AbstractInsnNode i : m.instructions) {
                if (i instanceof VarInsnNode s && s.getOpcode() == Opcodes.ASTORE && s.var == parameter.slot) {
                    return null; // A parameter the method assigns: not one object throughout.
                }
            }
            return "parameter " + parameter.slot;
        }
        var f = frames[index.get(p)];
        if (f == null) {
            return null;
        }
        switch (p.getOpcode()) {
            case Opcodes.DUP, Opcodes.CHECKCAST, Opcodes.ASTORE -> {
                return origin(f.getStack(f.getStackSize() - 1), frames, index, m, depth + 1);
            }
            case Opcodes.ALOAD -> {
                return origin(f.getLocal(((VarInsnNode) p).var), frames, index, m, depth + 1);
            }
            default -> {
                return null;
            }
        }
    }

    private static InsnList lockAnd(ClassNode cn, boolean isStatic, String hookName) {
        InsnList code = new InsnList();
        code.add(isStatic ? new LdcInsnNode(Type.getObjectType(cn.name)) : new VarInsnNode(Opcodes.ALOAD, 0));
        code.add(hook(MonitorsRt.class, hookName, "(Ljava/lang/Object;)V"));
        return code;
    }
}

package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Hooks.hook;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;

/**
 * Hooks for the run's own tracing collector ({@code Sandbox.preciseGc}): a frame's entry and exit, what each
 * reference local holds, and what the frame has only on its operand stack (each object or array it makes, each
 * reference a call returns into it) until the stack is next empty. It runs last on a method, on the rewritten code,
 * and with {@code lastUse} also marks the reads after which a local is dead.
 */
final class CollectorHooks {
    private final Program program;

    CollectorHooks(Program program) {
        this.program = program;
    }

    /**
     * For the run's own collector: the frame says when it starts and ends, what each reference local holds, and
     * what it has only on its operand stack (every reference a call returns into it, every object and array it
     * makes) until that stack is next empty. Done last, on the rewritten code: a hook has its instruction's effect
     * on the stack, so the analysis sees the same shapes.
     */
    void collected(ClassNode cn, MethodNode m) {
        if (m.instructions.size() == 0) {
            return;
        }
        boolean isStatic = (m.access & Opcodes.ACC_STATIC) != 0;
        boolean init = m.name.equals("<init>");
        AbstractInsnNode[] insns = m.instructions.toArray();
        // Where the operand stack is empty again: just after a label or a line number, and after what the frame saw. A
        // class compiled without line numbers has few labels, and a line may hold several statements.
        Set<AbstractInsnNode> statements = Collections.newSetFromMap(new IdentityHashMap<>());
        // With locals that die at their last use: the reads after which a slot is live on no path, and the stores no
        // path reads.
        Set<AbstractInsnNode> lastReads = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<AbstractInsnNode> deadStores = Collections.newSetFromMap(new IdentityHashMap<>());
        int maxStack = m.maxStack, maxLocals = m.maxLocals;
        try {
            m.maxStack += 8; // The hooks before this pass push a site's number, and a little more.
            m.maxLocals += 4;
            List<List<Integer>> successors = new ArrayList<>();
            for (int i = 0; i < insns.length; i++) {
                successors.add(new ArrayList<>(2));
            }
            Frame<BasicValue>[] frames = new Analyzer<>(new BasicInterpreter()) {
                @Override
                protected void newControlFlowEdge(int insn, int successor) {
                    successors.get(insn).add(successor);
                }

                @Override
                protected boolean newControlFlowExceptionEdge(int insn, int successor) {
                    successors.get(insn).add(successor);
                    return true;
                }
            }.analyze(cn.name, m);
            if (program.rewriting.lastUse()) {
                deadAfter(insns, frames, successors, lastReads, deadStores);
            }
            boolean boundary = true, seen = false;
            for (int i = 0; i < insns.length; i++) {
                AbstractInsnNode insn = insns[i];
                if (insn instanceof LabelNode || insn instanceof LineNumberNode) {
                    boundary = true;
                } else if (!(insn instanceof FrameNode)) {
                    boolean empty = frames[i] != null && frames[i].getStackSize() == 0;
                    if (empty && (boundary || seen)) {
                        statements.add(insn);
                        seen = false;
                    }
                    boundary = false;
                    seen |= shows(insn);
                }
            }
        } catch (AnalyzerException | RuntimeException e) {
            statements.clear(); // Then what the frame saw stays held until it returns: more than need be, never less.
            lastReads.clear();
            deadStores.clear();
        } finally {
            m.maxStack = maxStack;
            m.maxLocals = maxLocals;
        }
        // In a constructor the frame starts once the object exists: after its call of another constructor.
        AbstractInsnNode constructed = null;
        ArrayDeque<Boolean> news = new ArrayDeque<>();
        // The NEWs whose object is left on the stack by a DUP (past the hooks an allocation already has).
        Set<AbstractInsnNode> dupped = Collections.newSetFromMap(new IdentityHashMap<>());
        for (AbstractInsnNode insn : insns) {
            if (insn.getOpcode() == Opcodes.NEW) {
                AbstractInsnNode next = insn.getNext();
                while (next != null
                        && (next.getOpcode() < 0
                                || next instanceof LdcInsnNode
                                || next instanceof MethodInsnNode h
                                        && next.getOpcode() == Opcodes.INVOKESTATIC
                                        && (Hooks.isHook(h.owner) || h.owner.equals(Hooks.GC)))) {
                    next = next.getNext();
                }
                if (next != null && next.getOpcode() == Opcodes.DUP) {
                    dupped.add(insn);
                }
            }
        }
        // Until a constructor's frame starts, the frame on top is its caller's: nothing here may say what that holds.
        boolean framed = !init;
        for (AbstractInsnNode insn : insns) {
            if (framed && statements.contains(insn)) {
                // Not between a NEW and its label: a frame names the NEW by that label's place.
                if (insn.getOpcode() == Opcodes.NEW) {
                    m.instructions.insert(insn, hook(HeapRt.class, "gcStatement", "()V"));
                } else {
                    m.instructions.insertBefore(insn, hook(HeapRt.class, "gcStatement", "()V"));
                }
            }
            int op = insn.getOpcode();
            if (op == Opcodes.NEW) {
                news.push(dupped.contains(insn));
                // A full heap fails the allocation here, before any constructor runs. After the NEW: see above.
                InsnList fits = new InsnList();
                fits.add(new LdcInsnNode(Type.getObjectType(((TypeInsnNode) insn).desc)));
                fits.add(hook(HeapRt.class, "gcAllocate", "(Ljava/lang/Class;)V"));
                m.instructions.insert(insn, fits);
            } else if (op == Opcodes.ALOAD && framed && lastReads.contains(insn)) {
                InsnList dead = new InsnList(); // A compiled frame's slot is dead from here: it holds nothing.
                dead.add(new InsnNode(Opcodes.ACONST_NULL));
                dead.add(new LdcInsnNode(((VarInsnNode) insn).var));
                dead.add(hook(HeapRt.class, "gcLocal", "(Ljava/lang/Object;I)V"));
                m.instructions.insert(insn, dead);
            } else if (op == Opcodes.ASTORE && framed) {
                InsnList held = new InsnList();
                held.add(new InsnNode(deadStores.contains(insn) ? Opcodes.ACONST_NULL : Opcodes.DUP));
                held.add(new LdcInsnNode(((VarInsnNode) insn).var));
                held.add(hook(HeapRt.class, "gcLocal", "(Ljava/lang/Object;I)V"));
                m.instructions.insertBefore(insn, held);
            } else if (op == Opcodes.NEWARRAY || op == Opcodes.ANEWARRAY || op == Opcodes.MULTIANEWARRAY) {
                InsnList made = new InsnList();
                made.add(new InsnNode(Opcodes.DUP));
                made.add(hook(HeapRt.class, "gcArray", "(Ljava/lang/Object;)V"));
                m.instructions.insert(insn, made);
            } else if (insn instanceof InvokeDynamicInsnNode indy) {
                if (Type.getReturnType(indy.desc).getSort() >= Type.ARRAY) {
                    m.instructions.insert(insn, saw());
                }
            } else if (insn instanceof MethodInsnNode call) {
                if (call.name.equals("<init>")) {
                    if (news.isEmpty()) {
                        constructed = init && constructed == null ? insn : constructed;
                        framed = true;
                    } else if (news.pop()) {
                        m.instructions.insert(insn, saw()); // The object the NEW's DUP left on the stack.
                    }
                } else if (Type.getReturnType(call.desc).getSort() >= Type.ARRAY) {
                    m.instructions.insert(insn, saw());
                }
            }
        }
        if (init && constructed == null) {
            return; // No frame of its own: what it is passed is held by its caller's.
        }
        Object[] locals = ThisSlot.inHandler(cn, m, false);
        // The frame: entered with its reference parameters, left however the method is.
        InsnList enter = new InsnList();
        enter.add(hook(HeapRt.class, "gcEnter", "()V"));
        int slot = 0;
        if (!isStatic) {
            enter.add(new VarInsnNode(Opcodes.ALOAD, 0));
            enter.add(new LdcInsnNode(0));
            enter.add(hook(HeapRt.class, "gcLocal", "(Ljava/lang/Object;I)V"));
            slot = 1;
        }
        for (Type t : Type.getArgumentTypes(m.desc)) {
            if (t.getSort() >= Type.ARRAY) {
                enter.add(new VarInsnNode(Opcodes.ALOAD, slot));
                enter.add(new LdcInsnNode(slot));
                enter.add(hook(HeapRt.class, "gcLocal", "(Ljava/lang/Object;I)V"));
            }
            slot += t.getSize();
        }
        LabelNode start = new LabelNode(), end = new LabelNode(), handler = new LabelNode();
        for (AbstractInsnNode insn : m.instructions.toArray()) {
            if (insn.getOpcode() >= Opcodes.IRETURN && insn.getOpcode() <= Opcodes.RETURN) {
                m.instructions.insertBefore(insn, hook(HeapRt.class, "gcExit", "()V"));
            }
        }
        enter.add(start);
        if (constructed != null) {
            m.instructions.insert(constructed, enter);
        } else {
            m.instructions.insert(enter);
        }
        m.instructions.add(end);
        m.instructions.add(handler);
        if ((cn.version & 0xffff) >= Opcodes.V1_6) {
            m.instructions.add(
                    new FrameNode(Opcodes.F_FULL, locals.length, locals, 1, new Object[] {"java/lang/Throwable"}));
        }
        m.instructions.add(hook(HeapRt.class, "gcExit", "()V"));
        m.instructions.add(new InsnNode(Opcodes.ATHROW));
        m.tryCatchBlocks.add(new TryCatchBlockNode(start, end, handler, null));
    }

    /** Whether {@code insn} leaves a reference on the operand stack that the frame is told of. */
    private static boolean shows(AbstractInsnNode insn) {
        return switch (insn.getOpcode()) {
            case Opcodes.NEW, Opcodes.NEWARRAY, Opcodes.ANEWARRAY, Opcodes.MULTIANEWARRAY -> true;
            case Opcodes.INVOKEDYNAMIC -> Type.getReturnType(((InvokeDynamicInsnNode) insn).desc).getSort() >= Type.ARRAY;
            case Opcodes.INVOKEVIRTUAL, Opcodes.INVOKESPECIAL, Opcodes.INVOKESTATIC, Opcodes.INVOKEINTERFACE ->
                Type.getReturnType(((MethodInsnNode) insn).desc).getSort() >= Type.ARRAY;
            default -> false;
        };
    }

    /** Liveness of local slots, backwards to a fixed point over the control-flow graph, exception edges included. */
    private static void deadAfter(
            AbstractInsnNode[] insns,
            Frame<?>[] frames,
            List<List<Integer>> successors,
            Set<AbstractInsnNode> lastReads,
            Set<AbstractInsnNode> deadStores) {
        int n = insns.length;
        BitSet[] liveIn = new BitSet[n], liveOut = new BitSet[n];
        for (int i = 0; i < n; i++) {
            liveIn[i] = new BitSet();
            liveOut[i] = new BitSet();
        }
        for (boolean changed = true; changed; ) {
            changed = false;
            for (int i = n - 1; i >= 0; i--) {
                if (frames[i] == null) {
                    continue; // Unreachable.
                }
                BitSet out = new BitSet();
                for (int next : successors.get(i)) {
                    out.or(liveIn[next]);
                }
                BitSet in = (BitSet) out.clone();
                AbstractInsnNode insn = insns[i];
                if (insn instanceof VarInsnNode v) {
                    if (v.getOpcode() >= Opcodes.ISTORE && v.getOpcode() <= Opcodes.ASTORE) {
                        in.clear(v.var);
                    } else if (v.getOpcode() >= Opcodes.ILOAD && v.getOpcode() <= Opcodes.ALOAD) {
                        in.set(v.var);
                    } else {
                        return; // RET: a subroutine. Don't guess.
                    }
                } else if (insn instanceof IincInsnNode inc) {
                    in.set(inc.var);
                }
                if (!out.equals(liveOut[i]) || !in.equals(liveIn[i])) {
                    liveOut[i] = out;
                    liveIn[i] = in;
                    changed = true;
                }
            }
        }
        for (int i = 0; i < n; i++) {
            if (frames[i] != null && insns[i] instanceof VarInsnNode v && !liveOut[i].get(v.var)) {
                if (v.getOpcode() == Opcodes.ALOAD) {
                    lastReads.add(v);
                } else if (v.getOpcode() == Opcodes.ASTORE) {
                    deadStores.add(v);
                }
            }
        }
    }

    private static InsnList saw() {
        InsnList code = new InsnList();
        code.add(new InsnNode(Opcodes.DUP));
        code.add(hook(HeapRt.class, "gcSaw", "(Ljava/lang/Object;)V"));
        return code;
    }
}

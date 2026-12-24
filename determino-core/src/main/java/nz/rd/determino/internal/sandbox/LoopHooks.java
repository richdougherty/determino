package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Hooks.hook;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Hooks for the engine's loop detection: one at the head of every loop, saying whether the loop calls code nobody
 * sees ({@code work}), carries locals from one turn to the next ({@code carried}, with their values) or only looks
 * ({@code loop}); and a pair around each count ({@code counting}, {@code counted}), the field, element or atomic a
 * loop only steps by a constant. Counts are found on the method as written, and their bounds marked, before the rest
 * of the rewrite; the loop hooks go in after it.
 */
final class LoopHooks {
    /**
     * A count: from {@code from} to {@code to} (labels added round it) the code only steps a field, an array element or
     * an atomic by a constant, and drops what it read. {@code loop} is the head of the innermost loop of the method it
     * is in; null if it is in none (a method a loop calls to count, {@code stats.hit()}).
     */
    record Count(LabelNode from, LabelNode to, LabelNode loop) {}

    /** The counts of the method being rewritten, and the labels that bound them. */
    record Counts(List<Count> found, Set<AbstractInsnNode> marks) {
        static final Counts NONE = new Counts(List.of(), Set.of());
    }

    /** Atomics' methods that step their value by one (or by an argument that is a constant), and return it. */
    private static final Set<String> ATOMIC_STEPS = Set.of(
            "incrementAndGet", "getAndIncrement", "decrementAndGet", "getAndDecrement", "addAndGet", "getAndAdd");

    private static final Set<String> COUNTING_ATOMICS = Set.of(
            "java/util/concurrent/atomic/AtomicInteger",
            "java/util/concurrent/atomic/AtomicLong",
            "java/util/concurrent/atomic/AtomicIntegerArray",
            "java/util/concurrent/atomic/AtomicLongArray");

    private final RewriteContext ctx;
    private final Sites sites;
    private final ClassFacts facts;

    LoopHooks(RewriteContext ctx) {
        this.ctx = ctx;
        this.sites = ctx.sites;
        this.facts = ctx.facts;
    }

    /**
     * The hooks at {@code m}'s loop heads, and round its {@code counts} (found by {@link #counts} before the rewrite).
     * {@code simple} is the class's simple name, for where each loop is.
     */
    void add(MethodNode m, String simple, Counts counts) {
        countHooks(m, loops(m, simple), counts);
    }

    /**
     * A hook at the head of every loop: each label some later instruction jumps back to. At the head and not at the
     * jump, because a conditional jump back would need a branch of its own (and a frame) to hook only when taken; the
     * head is reached once more, on the way in, which the hook can't tell from a back-edge and needn't.
     */
    private Map<LabelNode, Integer> loops(MethodNode m, String simple) {
        Map<LabelNode, Integer> index = labelsAt(m);
        // Each loop head, and the last instruction that jumps back to it: between them is the loop's body.
        Map<LabelNode, Integer> ends = loopEnds(m, index);
        Set<LabelNode> heads = ends.keySet();
        if (heads.isEmpty()) {
            return Map.of();
        }
        // A loop that calls code nobody sees inside has a state of its own that may move on: it is working, whatever
        // it reads. Otherwise its own state is the locals it carries from one turn to the next (stores to, and reads
        // before storing again): their values go to the hook at its head, and a loop whose values come round again
        // is no more working than one that carries none. A local written before it is read in every turn carries
        // nothing over: `do { e = lvElement(buffer, offset); } while (e == null);` only looks. Only a loop with
        // nothing but what it looks at, or the same values once more, can be waiting for something to change.
        AbstractInsnNode[] all = m.instructions.toArray();
        BitSet[] live = null;
        boolean liveDone = false;
        Set<LabelNode> working = Collections.newSetFromMap(new IdentityHashMap<>());
        // For a loop that carries locals, each one's slot and its kind of value (the opcode that loads it).
        Map<LabelNode, TreeMap<Integer, Integer>> carried = new IdentityHashMap<>();
        for (Map.Entry<LabelNode, Integer> loop : ends.entrySet()) {
            int head = index.get(loop.getKey());
            TreeMap<Integer, Integer> stores = new TreeMap<>(); // Slot to load opcode, -1 if mixed.
            boolean unseen = false;
            for (int at = head; at <= loop.getValue() && !unseen; at++) {
                AbstractInsnNode in = all[at];
                if (in instanceof IincInsnNode inc) {
                    stores.merge(inc.var, Opcodes.ILOAD, (a, b) -> a.equals(b) ? a : -1);
                } else if (in instanceof VarInsnNode v
                        && v.getOpcode() >= Opcodes.ISTORE
                        && v.getOpcode() <= Opcodes.ASTORE) {
                    stores.merge(v.var, v.getOpcode() - Opcodes.ISTORE + Opcodes.ILOAD, (a, b) -> a.equals(b) ? a : -1);
                }
                // Code not stepped inside (the JDK's, or a copy's not stepped inside) is unseen: called directly, or
                // through the helper that judges the call by its receiver (JdkCalls).
                unseen = in instanceof MethodInsnNode c
                        && jdkCallIn(c) instanceof MethodInsnNode call
                        && !Hooks.isHook(call.owner)
                        && !ctx.program.view(call.owner).steppedInside()
                        && !STATELESS.contains(Program.realName(call.owner))
                        && !(call != c && tellsWhatItDid(call))
                        && !copysCall(c)
                        && !(call.name.equals("<init>") && facts.isJdkThrowable(call.owner));
            }
            if (unseen) {
                working.add(loop.getKey());
                continue;
            }
            if (stores.isEmpty()) {
                continue;
            }
            if (!liveDone) {
                live = liveLocals(m, all, index);
                liveDone = true;
            }
            if (live == null) {
                working.add(loop.getKey()); // A subroutine: which locals it carries isn't worked out.
                continue;
            }
            BitSet liveAtHead = live[head];
            stores.keySet().removeIf(slot -> !liveAtHead.get(slot) || onlyCounts(all, head, loop.getValue(), slot));
            for (int at = head; at <= loop.getValue(); at++) {
                if (all[at] instanceof VarInsnNode v
                        && v.getOpcode() >= Opcodes.ILOAD
                        && v.getOpcode() <= Opcodes.ALOAD) {
                    stores.computeIfPresent(v.var, (slot, load) -> load == v.getOpcode() ? load : -1);
                }
            }
            if (stores.containsValue(-1)) {
                working.add(
                        loop.getKey()); // A slot that holds two kinds of value: don't guess which it holds at the head.
            } else if (!stores.isEmpty()) {
                carried.put(loop.getKey(), stores);
            }
        }
        int line = 0, nth = 0;
        Map<LabelNode, Integer> siteOfHead = new IdentityHashMap<>();
        for (AbstractInsnNode insn : all) {
            if (insn instanceof LineNumberNode l) {
                line = l.line;
            }
            if (!(insn instanceof LabelNode head) || !heads.contains(head)) {
                continue;
            }
            // After the label's frame, and its line number if it has one (which is then the loop's line).
            AbstractInsnNode at = head;
            while (at.getNext() instanceof FrameNode
                    || at.getNext() instanceof LineNumberNode
                    || at.getNext() instanceof LabelNode) {
                at = at.getNext();
                if (at instanceof LineNumberNode l) {
                    line = l.line;
                }
            }
            InsnList hook = new InsnList();
            TreeMap<Integer, Integer> values = carried.get(head);
            if (values != null) {
                values.forEach((slot, load) -> {
                    hook.add(new VarInsnNode(load, slot));
                    hook.add(hook(
                            LoopsRt.class,
                            "carry",
                            "("
                                    + switch (load) {
                                        case Opcodes.ILOAD -> "I";
                                        case Opcodes.LLOAD -> "J";
                                        case Opcodes.FLOAD -> "F";
                                        case Opcodes.DLOAD -> "D";
                                        default -> "Ljava/lang/Object;";
                                    } + ")V"));
                });
            }
            // The class as the program knows it (a JDK class brought inside by its own name), for the scenario's loop
            // rules.
            String owner = ctx.ownerName(ctx.className());
            owner = owner.startsWith(Program.SURROGATE.replace('/', '.'))
                    ? owner.substring(Program.SURROGATE.length())
                    : owner;
            int site = sites.call(owner, "loop " + nth++, simple + "." + m.name + ":" + line, ctx.className());
            siteOfHead.put(head, site);
            hook.add(new LdcInsnNode(site));
            hook.add(
                    hook(LoopsRt.class, working.contains(head) ? "work" : values != null ? "carried" : "loop", "(I)V"));
            m.instructions.insert(at, hook);
        }
        return siteOfHead;
    }

    /**
     * Whether a call that a helper makes is a step that says, once it has returned, whether it changed anything ({@link
     * JdkSync#gave}): {@code while (!lock.tryLock())} is no more working than a loop round a compare-and-set.
     */
    private static boolean tellsWhatItDid(MethodInsnNode call) {
        return Program.realName(call.owner).startsWith("java/util/concurrent/")
                && JdkSync.mayOnlyLook(call.name, call.desc);
    }

    /** Whether a call by a copy stepped inside is a step ({@link JdkSync#copysCall}), as a synchroniser's {@code getState} is. */
    private static boolean copysCall(MethodInsnNode call) {
        return call.getPrevious() instanceof MethodInsnNode before
                && before.name.equals("copysCall")
                && Hooks.isHook(before.owner);
    }

    /** The JDK's call a call of a helper of {@link JdkCalls} makes; any other call as it is. */
    private MethodInsnNode jdkCallIn(MethodInsnNode call) {
        if (!call.owner.equals(ctx.className()) || !call.name.startsWith(JdkCalls.HELPER)) {
            return call;
        }
        for (MethodNode h : ctx.helpers()) {
            if (h.name.equals(call.name) && h.desc.equals(call.desc)) {
                for (AbstractInsnNode in : h.instructions) {
                    if (in instanceof MethodInsnNode made && !Hooks.isHook(made.owner)) {
                        return made;
                    }
                }
            }
        }
        return call;
    }

    /**
     * Hooks round each of {@code counts} ({@link #counts}), telling the engine which loop of the method it counts in (by its site
     * in {@code siteOfHead}), or -1 for a count in no loop of its method: it then counts for every loop the thread is in.
     */
    private void countHooks(MethodNode m, Map<LabelNode, Integer> siteOfHead, Counts counts) {
        for (Count c : counts.found) {
            Integer site = c.loop() == null ? Integer.valueOf(-1) : siteOfHead.get(c.loop());
            if (site != null) {
                m.instructions.insert(c.from(), hook(LoopsRt.class, "counting", "()V"));
                InsnList after = new InsnList();
                after.add(new LdcInsnNode(site));
                after.add(hook(LoopsRt.class, "counted", "(I)V"));
                m.instructions.insertBefore(c.to(), after);
            }
        }
    }

    /** Where each label is in {@code m}'s instructions: only labels, which are all that jumps and handlers name. */
    private static Map<LabelNode, Integer> labelsAt(MethodNode m) {
        Map<LabelNode, Integer> index = new IdentityHashMap<>();
        int i = 0;
        for (AbstractInsnNode insn : m.instructions) {
            if (insn instanceof LabelNode label) {
                index.put(label, i);
            }
            i++;
        }
        return index;
    }

    /** Each loop head (a label some later instruction jumps back to), and the index of the last instruction that does. */
    private static Map<LabelNode, Integer> loopEnds(MethodNode m, Map<LabelNode, Integer> index) {
        Map<LabelNode, Integer> ends = new IdentityHashMap<>();
        int at = -1;
        for (AbstractInsnNode insn : m.instructions) {
            at++;
            List<LabelNode> targets = insn instanceof JumpInsnNode j
                    ? List.of(j.label)
                    : insn instanceof TableSwitchInsnNode t
                            ? joined(t.labels, t.dflt)
                            : insn instanceof LookupSwitchInsnNode l ? joined(l.labels, l.dflt) : List.of();
            for (LabelNode target : targets) {
                if (index.get(target) < at) {
                    ends.merge(target, at, Math::max);
                }
            }
        }
        return ends;
    }

    /**
     * Finds the counts in {@code m}, and puts labels round each: {@code f += c} on a field ({@code this.turns++},
     * a static's too) or an element ({@code hits[i]++}) whose value goes nowhere else, an atomic's
     * {@code incrementAndGet()} (or {@code getAndIncrement}, {@code addAndGet(c)}, ... on an {@code AtomicInteger},
     * {@code AtomicLong} or their arrays) whose result is dropped, and {@code LongAdder}'s {@code increment()},
     * {@code decrement()} and {@code add(c)}. Whether the loop reads the count elsewhere is for the engine to see
     * ({@link nz.rd.determino.internal.engine.Ctx#counted}): a read through a method it calls is a read too.
     */
    static Counts counts(MethodNode m) {
        // Each count's first and last instruction, and where they are (found first: most methods have none).
        List<AbstractInsnNode[]> spans = new ArrayList<>();
        List<int[]> at = new ArrayList<>();
        int i = 0;
        for (AbstractInsnNode insn : m.instructions) {
            AbstractInsnNode last = countEnd(insn);
            if (last != null) {
                int j = i;
                for (AbstractInsnNode x = insn; x != last; x = x.getNext()) {
                    j++;
                }
                spans.add(new AbstractInsnNode[] {insn, last});
                at.add(new int[] {i, j});
            }
            i++;
        }
        if (spans.isEmpty()) {
            return Counts.NONE;
        }
        Map<LabelNode, Integer> index = labelsAt(m);
        Map<LabelNode, Integer> ends = loopEnds(m, index);
        List<Count> found = new ArrayList<>();
        Set<AbstractInsnNode> marks = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int k = 0; k < spans.size(); k++) {
            AbstractInsnNode[] span = spans.get(k);
            int first = at.get(k)[0], last = at.get(k)[1];
            LabelNode loop = null;
            int loopHead = -1;
            for (Map.Entry<LabelNode, Integer> e : ends.entrySet()) {
                int head = index.get(e.getKey());
                if (head <= first && e.getValue() >= last && head > loopHead) {
                    loop = e.getKey();
                    loopHead = head;
                }
            }
            LabelNode from = new LabelNode(), to = new LabelNode();
            m.instructions.insertBefore(span[0], from);
            m.instructions.insert(span[1], to);
            marks.add(from);
            marks.add(to);
            found.add(new Count(from, to, loop));
        }
        return found.isEmpty() ? Counts.NONE : new Counts(found, marks);
    }

    /** If a count starts at {@code insn} ({@link #counts}), its last instruction; else null. */
    private static AbstractInsnNode countEnd(AbstractInsnNode insn) {
        int op = insn.getOpcode();
        if (op == Opcodes.GETFIELD
                        && insn.getPrevious() != null
                        && insn.getPrevious().getOpcode() == Opcodes.DUP
                || op == Opcodes.GETSTATIC) {
            FieldInsnNode get = (FieldInsnNode) insn;
            AbstractInsnNode put = stepped(insn.getNext(), get.desc.equals("J"));
            return put instanceof FieldInsnNode f
                            && f.getOpcode() == (op == Opcodes.GETFIELD ? Opcodes.PUTFIELD : Opcodes.PUTSTATIC)
                            && f.owner.equals(get.owner)
                            && f.name.equals(get.name)
                            && f.desc.equals(get.desc)
                    ? put
                    : null;
        }
        if ((op == Opcodes.IALOAD
                        || op == Opcodes.LALOAD
                        || op == Opcodes.BALOAD
                        || op == Opcodes.SALOAD
                        || op == Opcodes.CALOAD)
                && insn.getPrevious() != null
                && insn.getPrevious().getOpcode() == Opcodes.DUP2) {
            AbstractInsnNode store = stepped(insn.getNext(), op == Opcodes.LALOAD);
            return store != null && store.getOpcode() == op - Opcodes.IALOAD + Opcodes.IASTORE ? store : null;
        }
        if (insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKEVIRTUAL) {
            if (call.owner.equals("java/util/concurrent/atomic/LongAdder")) {
                boolean constant =
                        call.name.equals("add") && call.desc.equals("(J)V") && isConstant(call.getPrevious());
                return call.name.equals("increment") || call.name.equals("decrement") || constant ? call : null;
            }
            if (!COUNTING_ATOMICS.contains(call.owner) || !ATOMIC_STEPS.contains(call.name)) {
                return null;
            }
            boolean array = call.owner.endsWith("Array");
            Type[] args = Type.getArgumentTypes(call.desc);
            boolean adds = call.name.equals("addAndGet") || call.name.equals("getAndAdd");
            int needed = (array ? 1 : 0) + (adds ? 1 : 0);
            if (args.length != needed || adds && !isConstant(call.getPrevious())) {
                return null;
            }
            AbstractInsnNode pop = call.getNext();
            boolean wide = Type.getReturnType(call.desc).getSize() == 2;
            return pop != null && pop.getOpcode() == (wide ? Opcodes.POP2 : Opcodes.POP) ? pop : null;
        }
        return null;
    }

    /** If {@code at} starts {@code + c} (or {@code - c}) and then a store, the store; else null. */
    private static AbstractInsnNode stepped(AbstractInsnNode at, boolean wide) {
        if (at == null || !isConstant(at)) {
            return null;
        }
        AbstractInsnNode arithmetic = at.getNext();
        if (arithmetic == null
                || !(wide
                        ? arithmetic.getOpcode() == Opcodes.LADD || arithmetic.getOpcode() == Opcodes.LSUB
                        : arithmetic.getOpcode() == Opcodes.IADD || arithmetic.getOpcode() == Opcodes.ISUB)) {
            return null;
        }
        AbstractInsnNode next = arithmetic.getNext();
        if (next != null
                && (next.getOpcode() == Opcodes.I2B
                        || next.getOpcode() == Opcodes.I2S
                        || next.getOpcode() == Opcodes.I2C)) {
            next = next.getNext(); // A byte, short or char count.
        }
        return next;
    }

    private static boolean isConstant(AbstractInsnNode insn) {
        if (insn == null) {
            return false;
        }
        int op = insn.getOpcode();
        return op >= Opcodes.ICONST_M1 && op <= Opcodes.LCONST_1
                || op == Opcodes.BIPUSH
                || op == Opcodes.SIPUSH
                || insn instanceof LdcInsnNode c && (c.cst instanceof Integer || c.cst instanceof Long);
    }

    /**
     * Whether, between {@code from} and {@code to}, the local in {@code slot} is only ever stepped on by a constant
     * ({@code spins++}, {@code n += 2}): a count kept for its own sake, which nothing in the loop reads otherwise. What
     * the loop does next doesn't depend on it, so it carries nothing that could get it anywhere.
     */
    private static boolean onlyCounts(AbstractInsnNode[] all, int from, int to, int slot) {
        for (int at = from; at <= to; at++) {
            if (all[at] instanceof VarInsnNode v
                    && v.var == slot
                    && v.getOpcode() >= Opcodes.ILOAD
                    && v.getOpcode() <= Opcodes.ALOAD) {
                if (v.getOpcode() != Opcodes.ILOAD && v.getOpcode() != Opcodes.LLOAD || at + 3 > to) {
                    return false;
                }
                AbstractInsnNode constant = all[at + 1], op = all[at + 2], store = all[at + 3];
                boolean isConstant = constant.getOpcode() >= Opcodes.ICONST_M1
                                && constant.getOpcode() <= Opcodes.LCONST_1
                        || constant.getOpcode() == Opcodes.BIPUSH
                        || constant.getOpcode() == Opcodes.SIPUSH
                        || constant instanceof LdcInsnNode c && (c.cst instanceof Integer || c.cst instanceof Long);
                int arithmetic = op.getOpcode();
                boolean isStep = arithmetic == Opcodes.IADD
                        || arithmetic == Opcodes.LADD
                        || arithmetic == Opcodes.ISUB
                        || arithmetic == Opcodes.LSUB;
                if (!isConstant
                        || !isStep
                        || !(store instanceof VarInsnNode back
                                && back.var == slot
                                && back.getOpcode() == v.getOpcode() - Opcodes.ILOAD + Opcodes.ISTORE)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * The local slots live where each instruction starts: those some path from there, through jumps, switches and
     * exception handlers, reads before it writes them. From the instructions alone (no frames: the code has hooks in
     * it by now). Null for code with a subroutine ({@code JSR}/{@code RET}), whose paths this doesn't follow.
     */
    private static BitSet[] liveLocals(MethodNode m, AbstractInsnNode[] all, Map<LabelNode, Integer> index) {
        int n = all.length;
        int[][] successors = new int[n][];
        List<List<Integer>> handlers = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            handlers.add(null);
        }
        for (TryCatchBlockNode t : m.tryCatchBlocks) {
            int handler = index.get(t.handler);
            for (int i = index.get(t.start); i < index.get(t.end); i++) {
                if (handlers.get(i) == null) {
                    handlers.set(i, new ArrayList<>(2));
                }
                handlers.get(i).add(handler);
            }
        }
        for (int i = 0; i < n; i++) {
            AbstractInsnNode insn = all[i];
            int op = insn.getOpcode();
            List<Integer> next = new ArrayList<>(2);
            if (op == Opcodes.JSR || op == Opcodes.RET) {
                return null;
            } else if (insn instanceof JumpInsnNode j) {
                next.add(index.get(j.label));
                if (op != Opcodes.GOTO && i + 1 < n) {
                    next.add(i + 1);
                }
            } else if (insn instanceof TableSwitchInsnNode t) {
                joined(t.labels, t.dflt).forEach(l -> next.add(index.get(l)));
            } else if (insn instanceof LookupSwitchInsnNode l) {
                joined(l.labels, l.dflt).forEach(x -> next.add(index.get(x)));
            } else if (!(op >= Opcodes.IRETURN && op <= Opcodes.RETURN || op == Opcodes.ATHROW) && i + 1 < n) {
                next.add(i + 1);
            }
            if (handlers.get(i) != null) {
                next.addAll(handlers.get(i)); // A store can't throw: the handler's reads are needed before any of them.
            }
            successors[i] = next.stream().mapToInt(Integer::intValue).toArray();
        }
        BitSet[] live = new BitSet[n];
        for (int i = 0; i < n; i++) {
            live[i] = new BitSet();
        }
        for (boolean changed = true; changed; ) {
            changed = false;
            for (int i = n - 1; i >= 0; i--) {
                BitSet in = new BitSet();
                for (int s : successors[i]) {
                    in.or(live[s]);
                }
                if (all[i] instanceof VarInsnNode v) {
                    if (v.getOpcode() >= Opcodes.ISTORE && v.getOpcode() <= Opcodes.ASTORE) {
                        in.clear(v.var);
                    } else {
                        in.set(v.var);
                    }
                } else if (all[i] instanceof IincInsnNode inc) {
                    in.set(inc.var);
                }
                if (!in.equals(live[i])) {
                    live[i] = in;
                    changed = true;
                }
            }
        }
        return live;
    }

    /** JDK classes a call into which can't move anything on: values that never change, and functions of their arguments. */
    private static final Set<String> STATELESS = Set.of(
            "java/lang/String",
            "java/lang/Integer",
            "java/lang/Long",
            "java/lang/Boolean",
            "java/lang/Character",
            "java/lang/Byte",
            "java/lang/Short",
            "java/lang/Double",
            "java/lang/Float",
            "java/lang/Math",
            "java/lang/StrictMath",
            "java/util/Objects",
            "java/lang/Enum");

    private static List<LabelNode> joined(List<LabelNode> labels, LabelNode dflt) {
        List<LabelNode> all = new ArrayList<>(labels);
        all.add(dflt);
        return all;
    }
}

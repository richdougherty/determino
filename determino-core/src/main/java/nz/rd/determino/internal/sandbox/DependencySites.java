package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.ClassFacts.isGuest;
import static nz.rd.determino.internal.sandbox.Hooks.hook;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceValue;

/**
 * The sites a method's loads depend on, for the memory models that order an access after only what it depends on.
 * Before the rewrite it finds, on the method as written, which loads produced each read's receiver, each call's
 * arguments, and each field store's value; after it, when every instruction has its site, it records those as the
 * sites' sources, hands a call's arguments' sources to the callee ({@code handOver}), and makes a parameter a site
 * of its own where something reads through it.
 */
final class DependencySites {
    private final RewriteContext ctx;
    private final Sites sites;
    private final ClassNode cn;
    private final MethodNode m;
    /** A reference parameter's marker (not an instruction): a source standing for what the caller handed over. */
    private final Map<AbstractInsnNode, Integer> parameters = new IdentityHashMap<>();
    /** Per call into instrumented code, the loads each argument came from ({@link #receiverProducers}). */
    private final Map<AbstractInsnNode, List<List<AbstractInsnNode>>> arguments = new IdentityHashMap<>();
    /** Each {@code GETFIELD}, in code order, and the loads its receiver came from ({@link #receiverProducers}). */
    private final List<Traced> producers = new ArrayList<>();
    /** Each instruction of the method as written, by its place in it: the order sources are given in. */
    private final Map<AbstractInsnNode, Integer> index = new IdentityHashMap<>();
    /** The calls that stayed calls, in order, and where each is ({@code where#ordinal}). */
    private final List<MethodInsnNode> calls = new ArrayList<>();

    private final Map<AbstractInsnNode, String> callWhere = new IdentityHashMap<>();
    /** What each field store's value was computed from. */
    private final StoreSources stores;

    /** Finds what {@code m}'s reads, calls and stores depend on, on the method as written: before it is rewritten. */
    DependencySites(RewriteContext ctx, ClassNode cn, MethodNode m) {
        this.ctx = ctx;
        this.sites = ctx.sites;
        this.cn = cn;
        this.m = m;
        AbstractInsnNode[] insns = m.instructions.toArray();
        for (int i = 0; i < insns.length; i++) {
            index.put(insns[i], i);
        }
        receiverProducers(cn, m, insns, index, parameters, arguments, producers);
        this.stores = new StoreSources(cn, m);
    }

    /** A read, and the loads its receiver came from; null where it can't be traced. */
    private record Traced(AbstractInsnNode read, List<AbstractInsnNode> loads) {}

    /** {@code ids} in a defined order (ascending, each once): the same sources give the same array in any JVM. */
    private static int[] sorted(int[] ids) {
        return java.util.Arrays.stream(ids).sorted().distinct().toArray();
    }

    /**
     * A call the rewrite has been through, at {@code where} and the {@code ordinal}-th instruction: if it is still the
     * call (not replaced by a hook) and goes into instrumented code, it will hand over its arguments' sources.
     */
    void called(MethodInsnNode call, String where, int ordinal) {
        if (arguments.containsKey(call) && call.getNext() != null) { // Still the call (not replaced by a hook).
            calls.add(call);
            callWhere.put(call, where + "#" + ordinal);
        }
    }

    /** Whether a load gave the index, or the offset, of the element that the call {@code element} accesses, or may have. */
    boolean isIndexed(AbstractInsnNode element) {
        return !stores.analysed
                || stores.indexes.getOrDefault(element, Set.of()).stream().anyMatch(load -> !isConstant(load));
    }

    /** A static final field's load, an array's base offset as a rule: the same whenever it is made. */
    private boolean isConstant(AbstractInsnNode load) {
        return load.getOpcode() == Opcodes.GETSTATIC
                && load instanceof FieldInsnNode f
                && (ctx.facts.fieldsOf(f.owner).getOrDefault(f.name, 0) & Opcodes.ACC_FINAL) != 0;
    }

    /**
     * After the rewrite, with {@code siteOf} each rewritten instruction's site: the sources of each read and store,
     * the hand-overs before calls, and the parameters' sites on entry. {@code simple} is the class's simple name.
     */
    void record(Map<AbstractInsnNode, Integer> siteOf, String simple) {
        // A parameter is a site when something here reads through it or hands it on.
        Map<Integer, Integer> parameterSites = new TreeMap<>();
        boolean isStaticMethod = (m.access & Opcodes.ACC_STATIC) != 0;
        String method = m.name + m.desc + (isStaticMethod ? " static" : "");
        Function<AbstractInsnNode, Integer> idOf = insn -> {
            Integer parameter = parameters.get(insn);
            return parameter == null
                    ? siteOf.get(insn)
                    : parameterSites.computeIfAbsent(
                            parameter,
                            i -> sites.parameter(cn.name.replace('/', '.'), method, i, simple + "." + m.name));
        };
        // A read's receiver was produced by these loads, if every one of them is itself a site.
        // In code order, so that the parameters' sites are numbered the same in every JVM.
        reads:
        for (Traced t : producers) {
            Integer site = siteOf.get(t.read());
            if (site == null || t.loads() == null) {
                continue;
            }
            int[] ids = new int[t.loads().size()];
            for (int i = 0; i < ids.length; i++) {
                Integer id = idOf.apply(t.loads().get(i));
                if (id == null) {
                    continue reads;
                }
                ids[i] = id;
            }
            sites.sources(site, sorted(ids));
        }
        // A call into instrumented code hands over what each argument was produced by, for the callee's parameters.
        for (MethodInsnNode call : calls) {
            List<List<AbstractInsnNode>> args = arguments.get(call);
            int[][] ids = new int[args.size()][];
            boolean any = false;
            for (int a = 0; a < ids.length; a++) {
                List<AbstractInsnNode> loads = args.get(a);
                if (loads == null) {
                    continue;
                }
                int[] out = new int[loads.size()];
                for (int i = 0; out != null && i < out.length; i++) {
                    Integer id = idOf.apply(loads.get(i));
                    if (id == null) {
                        out = null;
                    } else {
                        out[i] = id;
                    }
                }
                ids[a] = out == null ? null : sorted(out);
                any |= out != null;
            }
            if (any) {
                InsnList hand = new InsnList();
                String callee = call.name + call.desc + (call.getOpcode() == Opcodes.INVOKESTATIC ? " static" : "");
                String at = callWhere.get(call);
                hand.add(new LdcInsnNode(sites.handOver(
                        at.substring(0, at.lastIndexOf('#')),
                        Integer.parseInt(at.substring(at.lastIndexOf('#') + 1)),
                        ctx.className(),
                        new Sites.HandOver(callee, ids))));
                hand.add(hook(MemoryRt.class, "handOver", "(I)V"));
                m.instructions.insertBefore(call, hand);
            }
        }
        if (!parameterSites.isEmpty()) {
            // On entry: each parameter's site takes what the call handed over, if it was this call.
            InsnList prologue = new InsnList();
            int[] slotOf = parameterSlots(m);
            int last = -1;
            for (Map.Entry<Integer, Integer> e : parameterSites.entrySet()) {
                prologue.add(new VarInsnNode(Opcodes.ALOAD, slotOf[e.getKey()]));
                prologue.add(new LdcInsnNode(e.getValue()));
                prologue.add(hook(MemoryRt.class, "parameter", "(Ljava/lang/Object;I)V"));
                last = e.getValue();
            }
            sites.lastParameter(last);
            m.instructions.insert(prologue);
        }
        // What each element's index was computed from.
        List<AbstractInsnNode> elements = new ArrayList<>(stores.indexes.keySet());
        elements.sort(java.util.Comparator.comparingInt(index::get));
        // Calls on one line are one site, which is after what gave any of their indexes.
        Map<Integer, java.util.TreeSet<Integer>> producers = new TreeMap<>();
        for (AbstractInsnNode element : elements) {
            Integer site = StoreSources.isUnsafe(element)
                    ? Integer.valueOf(AddressDependencies.UNSITED_ELEMENT)
                    : siteOf.get(element);
            if (site != null && stores.analysed) {
                java.util.TreeSet<Integer> from = producers.computeIfAbsent(site, k -> new java.util.TreeSet<>());
                for (AbstractInsnNode load : stores.indexes.get(element)) {
                    if (siteOf.get(load) != null) {
                        from.add(siteOf.get(load));
                    } else if (StoreSources.isUnsafe(load)) {
                        from.add(AddressDependencies.UNSITED);
                    }
                }
            }
        }
        producers.forEach((site, from) ->
                sites.indexes(site, from.stream().mapToInt(i -> i).toArray()));
        // What each field store's value was computed from, and the loads that go nowhere else (for the models that
        // order a write after only what it depends on).
        if (stores.analysed) {
            Set<AbstractInsnNode> escaped = stores.escaped;
            stores.stores.forEach((store, loads) -> {
                if (siteOf.get(store) == null) {
                    escaped.addAll(loads); // A store the model isn't told the site of.
                }
            });
            // In code order, and each store's constants in a fixed one: not in the order of an identity map or of
            // Set.copyOf, which differ from JVM to JVM.
            List<AbstractInsnNode> inOrder = new ArrayList<>(stores.stores.keySet());
            inOrder.sort(java.util.Comparator.comparingInt(index::get));
            for (AbstractInsnNode store : inOrder) {
                Integer site = siteOf.get(store);
                if (site == null) {
                    continue;
                }
                sites.sources(
                        site,
                        sorted(stores.stores.get(store).stream()
                                .filter(l -> siteOf.get(l) != null && !escaped.contains(l))
                                .mapToInt(siteOf::get)
                                .toArray()));
                FieldInsnNode f = (FieldInsnNode) store;
                List<Object> constants = new ArrayList<>(stores.constants.getOrDefault(store, Set.of()));
                constants.sort(java.util.Comparator.comparing(String::valueOf));
                for (Object c : constants) {
                    Object constant = StoreSources.as(c, f.desc);
                    // Not a store whose field is known only once it runs: a later run would know more than the first.
                    if (constant != null && !sites.isLinked(site)) {
                        Sites.Site record = sites.get(site);
                        sites.constant(ctx.ownerName(ctx.className()), record.owner() + "." + record.name(), constant);
                    }
                }
            }
            siteOf.forEach((insn, site) -> {
                if ((insn.getOpcode() == Opcodes.GETFIELD || insn.getOpcode() == Opcodes.GETSTATIC)
                        && !escaped.contains(insn)) {
                    sites.contained(site);
                }
            });
        }
    }

    /**
     * For each GETFIELD of {@code insns} ({@code index}: each one's place), in code order, the field loads its
     * receiver came from, into {@code out}; a null list where it can't be traced (a call, an element). A reference
     * parameter (or {@code this}) is a source too, given as a marker in {@code parameters} (marker to argument index). And per call into instrumented code, the same for each argument ({@code arguments}).
     */
    private static void receiverProducers(
            ClassNode cn,
            MethodNode m,
            AbstractInsnNode[] insns,
            Map<AbstractInsnNode, Integer> index,
            Map<AbstractInsnNode, Integer> parameters,
            Map<AbstractInsnNode, List<List<AbstractInsnNode>>> arguments,
            List<Traced> out) {
        if (!traces(insns)) {
            return; // No read to trace, no call to hand over to: the analysis would find nothing to use.
        }
        Frame<SourceValue>[] frames;
        try {
            frames = new Analyzer<>(new ReferenceSources()).analyze(cn.name, m);
        } catch (AnalyzerException | RuntimeException e) {
            return; // Nothing traced: every read falls back.
        }
        // Constructors' and initialisers' parameters aren't tracked: `this` can't be handed to a hook before super().
        if (!m.name.startsWith("<")) {
            int[] slots = parameterSlots(m);
            Type[] types = Type.getArgumentTypes(m.desc);
            boolean isStatic = (m.access & Opcodes.ACC_STATIC) != 0;
            for (int a = 0; a < slots.length; a++) {
                int t = isStatic ? a : a - 1;
                if (t < 0 || types[t].getSort() >= Type.ARRAY) {
                    parameters.put(frames[0].getLocal(slots[a]).insns.iterator().next(), a);
                }
            }
        }
        for (int i = 0; i < insns.length; i++) {
            if (insns[i].getOpcode() == Opcodes.GETFIELD && frames[i] != null) {
                List<AbstractInsnNode> found = new ArrayList<>();
                var receiver = frames[i].getStack(frames[i].getStackSize() - 1);
                out.add(new Traced(
                        insns[i], trace(receiver, frames, index, found, new HashSet<>(), parameters) ? found : null));
            } else if (insns[i] instanceof MethodInsnNode call
                    && frames[i] != null
                    && !call.name.startsWith("<")
                    && (isGuest(call.owner) || call.owner.startsWith(Program.SURROGATE))) {
                Type[] types = Type.getArgumentTypes(call.desc);
                boolean isStatic = call.getOpcode() == Opcodes.INVOKESTATIC;
                int n = types.length + (isStatic ? 0 : 1);
                int base = frames[i].getStackSize() - n;
                List<List<AbstractInsnNode>> args = new ArrayList<>();
                for (int a = 0; a < n; a++) {
                    int t = isStatic ? a : a - 1;
                    List<AbstractInsnNode> found = new ArrayList<>();
                    boolean reference = t < 0 || types[t].getSort() >= Type.ARRAY;
                    args.add(
                            reference
                                            && trace(
                                                    frames[i].getStack(base + a),
                                                    frames,
                                                    index,
                                                    found,
                                                    new HashSet<>(),
                                                    parameters)
                                    ? found
                                    : null);
                }
                arguments.put(call, args);
            }
        }
    }

    /** Whether {@link #receiverProducers} has anything to trace in {@code insns}: a GETFIELD, or a call it follows. */
    private static boolean traces(AbstractInsnNode[] insns) {
        for (AbstractInsnNode i : insns) {
            if (i.getOpcode() == Opcodes.GETFIELD
                    || i instanceof MethodInsnNode call
                            && !call.name.startsWith("<")
                            && (isGuest(call.owner) || call.owner.startsWith(Program.SURROGATE))) {
                return true;
            }
        }
        return false;
    }

    /** The local slot of each of a method's parameters, {@code this} first (for an instance method). */
    private static int[] parameterSlots(MethodNode m) {
        Type[] types = Type.getArgumentTypes(m.desc);
        boolean isStatic = (m.access & Opcodes.ACC_STATIC) != 0;
        int[] slots = new int[types.length + (isStatic ? 0 : 1)];
        int slot = 0;
        for (int a = 0; a < slots.length; a++) {
            slots[a] = slot;
            slot += isStatic || a > 0 ? types[isStatic ? a : a - 1].getSize() : 1;
        }
        return slots;
    }

    private static boolean trace(
            SourceValue v,
            Frame<SourceValue>[] frames,
            Map<AbstractInsnNode, Integer> index,
            List<AbstractInsnNode> found,
            Set<AbstractInsnNode> seen,
            Map<AbstractInsnNode, Integer> parameters) {
        if (v.insns.isEmpty()) {
            return false; // Not known.
        }
        if (ReferenceSources.untracked(v)) {
            return false; // A primitive on some path: not followed, as at its own instruction.
        }
        // In code order: a value merged from more than two places holds them in a HashSet, in identity-hash order.
        List<AbstractInsnNode> from = new ArrayList<>(v.insns);
        from.sort(java.util.Comparator.comparingInt(p -> index.getOrDefault(p, -1))); // At most one is a parameter's.
        for (AbstractInsnNode p : from) {
            if (!seen.add(p)) {
                continue;
            }
            if (p instanceof ReferenceSources.Given) {
                if (!parameters.containsKey(p)) {
                    return false; // A constructor's, or a caught exception: not tracked.
                }
                found.add(p);
                continue;
            }
            var frame = frames[index.get(p)];
            switch (p.getOpcode()) {
                case Opcodes.GETFIELD, Opcodes.GETSTATIC -> found.add(p);
                case Opcodes.NEW,
                        Opcodes.ACONST_NULL,
                        Opcodes.LDC,
                        Opcodes.ANEWARRAY,
                        Opcodes.NEWARRAY,
                        Opcodes.MULTIANEWARRAY -> {} // Made here.
                case Opcodes.ALOAD -> {
                    int var = ((VarInsnNode) p).var;
                    if (frame == null || !trace(frame.getLocal(var), frames, index, found, seen, parameters)) {
                        return false;
                    }
                }
                case Opcodes.ASTORE, Opcodes.DUP, Opcodes.CHECKCAST -> {
                    if (frame == null
                            || !trace(
                                    frame.getStack(frame.getStackSize() - 1), frames, index, found, seen, parameters)) {
                        return false;
                    }
                }
                default -> {
                    return false; // A call, an array element, a stack shuffle: not followed.
                }
            }
        }
        return true;
    }
}

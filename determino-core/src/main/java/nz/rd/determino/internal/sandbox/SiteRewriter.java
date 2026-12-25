package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.ClassFacts.isGuest;
import static nz.rd.determino.internal.sandbox.Hooks.hook;
import static nz.rd.determino.internal.sandbox.Hooks.just;
import static nz.rd.determino.internal.sandbox.Hooks.wrap;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import nz.rd.determino.internal.host.HostAgent;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Rewrites guest bytecode onto the hooks ({@link Rt#HOOKS}), working on ASM's tree: a fact about an instruction is
 * found and used at the instruction, with nothing to keep in step between an analysis and an emitter.
 *
 * <p>The invariant: an instruction becomes one static call with the same effect on the
 * operand stack (after a constant pushed for it: its site's id), so stack map frames stay valid. The one frame
 * written by hand is the handler added to a synchronized method.
 *
 * <p>What it rewrites: fields and array elements; monitors and synchronized methods, and the ones C2 may elide or
 * coarsen; wait and notify, threads and class initialisation; loops' back-edges; the JDK's atomics, VarHandles and
 * Unsafe; and calls that reach outside the run (the clocks, {@code System}'s properties, files, sockets, URLs and what
 * a JVM keeps in statics), each redirected to the run's own or refused by name. Calls into JDK code that isn't
 * surrogates run as they are.
 */
final class SiteRewriter {
    /**
     * Where a class of the program's keeps its static initialiser's body: the JVM's own {@code <clinit>} is left
     * with nothing to do, and the run initialises the class itself ({@link ClassInit#initialise}).
     */
    static final String INIT_BODY = "$determino$clinit";

    private final Program program;
    private final Sites sites;
    /** Renames the surrogate JDK classes, wherever they are named: in the guest's code and in the surrogates' own. */
    private final SurrogateNames surrogateNames;

    private final ClassFacts facts;
    private final RewriteContext ctx;
    private final LoopHooks loops;
    private final CollectorHooks collector;
    private final MonitorHooks monitors;
    private final LoggingCopy logging;
    private final HostCalls host;
    private final AtomicCalls atomics;
    private final Surrogates copies;
    private final FieldSites fields;
    private final JdkCalls jdk;
    private final Crossings crossings;
    private final Seams seams;
    private final LoaderCalls loaders;
    private final Lambdas lambdas;
    private final StaticInits inits;
    private final RandomCalls randoms;
    private final StreamCalls streams;
    private final Inlining inlining;
    private final FaultHooks faults;

    SiteRewriter(Program program, Sites sites) {
        this.program = program;
        this.sites = sites;
        this.surrogateNames = new SurrogateNames(program);
        this.facts = new ClassFacts(program, surrogateNames);
        this.ctx = new RewriteContext(program, sites, facts);
        this.loops = new LoopHooks(ctx);
        this.collector = new CollectorHooks(program);
        this.monitors = new MonitorHooks(ctx);
        this.logging = new LoggingCopy(ctx);
        this.host = new HostCalls(ctx);
        this.atomics = new AtomicCalls(ctx);
        this.copies = new Surrogates(ctx, logging);
        this.jdk = new JdkCalls(ctx);
        this.crossings = new Crossings(ctx, jdk);
        this.fields = new FieldSites(ctx, copies, crossings, jdk);
        this.seams = new Seams(program, facts);
        this.loaders = new LoaderCalls(ctx);
        this.lambdas = new Lambdas(ctx, jdk);
        this.inits = new StaticInits(ctx);
        this.randoms = new RandomCalls(ctx);
        this.streams = new StreamCalls(ctx, copies);
        this.inlining = new Inlining(ctx);
        this.faults = new FaultHooks(ctx);
    }

    /** Whether a class (by internal name) is the program's, and so rewritten ({@link ClassFacts#isGuest}). */
    static boolean isGuest(String internalName) {
        return ClassFacts.isGuest(internalName);
    }

    byte[] rewrite(byte[] classFile) {
        if (!HostAgent.attempted() && usesSecurityApis(classFile)) {
            // The JDK code behind these reads the wall clock and its own randomness: make that answer from the run
            // (HostAgent) before the program gets to call it.
            HostAgent.ensureInstalled();
        }
        ClassNode cn = new ClassNode();
        ClassReader reader = new ClassReader(classFile);
        reader.accept(new ClassRemapper(cn, surrogateNames), 0);
        if ((cn.version & 0xffff) < Opcodes.V1_5) {
            cn.version = Opcodes.V1_5; // The first whose code may hold a class as a constant, as the hooks' calls do.
        }
        // Only call sites and constants the class links itself can be a lambda's or keep a run's state: the rewriter's
        // own call sites are all Bridges'. Without any, the passes that look for them needn't go through its code.
        boolean dynamic = Lambdas.linksDynamically(reader, classFile);
        // Before any path that rewrites it, the quiet one for a copy not stepped inside included: else what that path
        // asks of the context (the class's own name) is the class rewritten before.
        ctx.begin(cn);
        List<Runnable> stateless = inits.statelessUses(cn);
        if (cn.name.startsWith(Program.SURROGATE)) {
            copies.collectionAccess(cn);
            Surrogates.elementsHashes(cn);
        } else {
            absentTypes(cn);
        }
        seams.cross(cn);
        if (isGuest(cn.name)) {
            // The run's collector owns finalization. The host's machinery must not see an override: it would run the
            // body on a thread of its own, outside the run.
            for (MethodNode m : cn.methods) {
                if (ClassFacts.isFinalizer(m)) {
                    m.name = FINALIZE;
                }
            }
        }
        if (cn.name.startsWith(Program.SURROGATE) && !program.view(cn.name).steppedInside()) {
            // A copy not stepped inside, there for its hashes: each hashCode it asks of a key, and each identity hash,
            // is the sandbox's. Where it waits (its monitors, parks, the thread it is on) is the run's (CopyBlocking).
            // A stream's or Arrays' parallel helper also sorts in parallel: the run's.
            String original = cn.name.substring(Program.SURROGATE.length());
            boolean poolHelper = program.parallelHelper(
                    original.indexOf('$') < 0 ? original : original.substring(0, original.indexOf('$')));
            Lambdas.deserializes(cn, Map.of()); // Map.Entry.comparingByKey(), a serializable lambda.
            String simple = original.substring(original.lastIndexOf('/') + 1);
            for (MethodNode m : cn.methods) {
                copies.bridgeConstructors(m, true);
                jdk.traversalStarts(cn, m);
                int line = 0;
                for (AbstractInsnNode insn : m.instructions.toArray()) {
                    if (insn instanceof LineNumberNode l) {
                        line = l.line;
                    }
                    if (CopyBlocking.instruction(m, insn)) {
                        // Where it waits, the run's.
                    } else if (insn instanceof MethodInsnNode call && jdk.collects(call)) {
                        jdk.collected(m, call, simple + "." + Lambdas.written(m.name) + ":" + line);
                    } else if (insn instanceof MethodInsnNode call && jdk.traverses(m, call)) {
                        jdk.traversed(m, call, simple + "." + Lambdas.written(m.name) + ":" + line);
                    } else if (insn instanceof MethodInsnNode call && jdk.runsTheProgram(call)) {
                        jdk.programRan(m, call, simple + "." + Lambdas.written(m.name) + ":" + line);
                    } else if (insn instanceof MethodInsnNode call
                            && call.getOpcode() == Opcodes.INVOKESTATIC
                            && call.owner.equals("java/lang/System")
                            && (call.name.equals("nanoTime") || call.name.equals("currentTimeMillis"))) {
                        // And when it waits, by the run's clock: a copy's deadline arithmetic (a condition's
                        // awaitNanos: the deadline it re-parks against) must agree with the run's parks, which move
                        // the virtual clock. Reading the host's clock, it re-parked for 50 real milliseconds, each
                        // park 50 virtual ones (a 50 ms wait took 297 s of the run's time).
                        m.instructions.set(call, hook(TimeRt.class, call.name, call.desc));
                    } else if (insn instanceof MethodInsnNode call
                            && (call.owner.startsWith("jdk/internal/") || call.owner.startsWith("sun/"))
                            && (call.getOpcode() == Opcodes.INVOKESTATIC
                                    || call.getOpcode() == Opcodes.INVOKEVIRTUAL
                                    || call.getOpcode() == Opcodes.INVOKEINTERFACE)) {
                        // The JDK's internals (Unsafe, for a ConcurrentHashMap's own compare-and-sets; the stream
                        // copies'
                        // JavaUtilCollectionAccess, an interface, for Stream.toList), which a copy outside java.base
                        // can't name: linked for it, with the access it had. It runs as it was written.
                        boolean isStatic = call.getOpcode() == Opcodes.INVOKESTATIC;
                        String desc = Surrogates.unnamed(
                                isStatic ? call.desc : "(L" + call.owner + ";" + call.desc.substring(1));
                        m.instructions.set(
                                call,
                                new InvokeDynamicInsnNode(
                                        call.name,
                                        desc,
                                        Surrogates.BRIDGE_AS,
                                        isStatic ? "static" : "virtual",
                                        call.owner,
                                        call.desc));
                    } else if (insn instanceof FieldInsnNode f && f.desc.startsWith("Ljdk/internal/")) {
                        f.desc = "Ljava/lang/Object;"; // Its own field of a type it can't name: held as an object.
                    } else if (insn instanceof FrameNode frame) {
                        for (List<Object> types : Arrays.asList(frame.local, frame.stack)) {
                            for (int i = 0; types != null && i < types.size(); i++) {
                                if (types.get(i) instanceof String t && t.startsWith("jdk/internal/")) {
                                    types.set(i, "java/lang/Object");
                                }
                            }
                        }
                    } else if (insn instanceof MethodInsnNode call
                            && call.getOpcode() != Opcodes.INVOKEINTERFACE
                            && copies.bridgeUnreachable(m, call)) {
                        // A method of a JDK class left outside that only its own package may call (Hashtable's
                        // Collections.synchronizedSet(set, this)): linked for it, as for any surrogate.
                    } else if (poolHelper
                            && insn instanceof MethodInsnNode call
                            && call.getOpcode() == Opcodes.INVOKESTATIC
                            && Program.realName(call.owner).equals("java/util/Arrays")
                            && Hooks.has(CommonPoolRt.class, "arrays_" + call.name, call.desc)) {
                        m.instructions.set(
                                call,
                                hook(
                                        CommonPoolRt.class,
                                        "arrays_" + call.name,
                                        call.desc)); // SortedOps' Arrays.parallelSort
                    } else if (insn instanceof MethodInsnNode call
                            && call.getOpcode() == Opcodes.INVOKESPECIAL
                            && seededConstructor(m, call)) {
                        // Collections.shuffle's own Random: seeded by the run, not the host's clock and counter.
                    } else if (insn instanceof MethodInsnNode call
                            && (call.name.equals("identityHashCode") || call.name.equals("availableProcessors"))
                            && hooked(m, call, simple + "." + Lambdas.written(m.name) + ":" + line)) {
                        // An IdentityHashMap's keys, and a HashMap's that share a hash. How many a ConcurrentHashMap's
                        // resize is shared among, and whether a LinkedTransferQueue spins: the run's processors, not
                        // the host's, so that a run is the same on another machine.
                    } else if (insn instanceof MethodInsnNode call
                            && call.owner.equals("java/lang/Thread")
                            && (threadBuilderCall(call)
                                    || !PAUSES.contains(call.name)
                                            && JdkHooks.everywhere(call)
                                            && hooked(m, call, simple + "." + Lambdas.written(m.name) + ":" + line))) {
                        // Threads of its own (Gatherers.mapConcurrent's, one for each element): the run's, made, started,
                        // asked and waited for as the program's are.
                    } else if (insn instanceof MethodInsnNode call) {
                        if (!jdk.elementRead(m, call, simple + "." + Lambdas.written(m.name) + ":" + line)) {
                            copies.hashCall(m, call);
                        }
                    } else if (insn instanceof FieldInsnNode f && isGuest(f.owner)) {
                        // A field it inherits from the JDK's own class, out of reach from here: bridged.
                        String declaring = f.owner;
                        Integer access = null;
                        while (declaring != null
                                && isGuest(declaring)
                                && (access = facts.fieldsOf(declaring).get(f.name)) == null) {
                            declaring = facts.superName(declaring);
                        }
                        if (access == null && declaring != null) {
                            copies.bridgeField(m, f, declaring);
                        }
                    } else if (insn instanceof FieldInsnNode f) {
                        // A field of a JDK class left outside that only its package may reach (Collections comparing
                        // with Comparators.NaturalOrderComparator.INSTANCE): bridged.
                        copies.bridgeField(m, f, f.owner);
                    }
                }
                CopyBlocking.synchronizedMethod(cn, m);
            }
            for (FieldNode f : cn.fields) {
                if (f.desc.startsWith("Ljdk/internal/")) {
                    f.desc = "Ljava/lang/Object;";
                    f.signature = null;
                }
            }
            if (facts.inheritsIdentityHash(cn)) {
                MethodNode h =
                        new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_SYNTHETIC, "hashCode", "()I", null, null);
                h.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
                h.instructions.add(hook(SeedsRt.class, "identityHashCode", "(Ljava/lang/Object;)I"));
                h.instructions.add(new InsnNode(Opcodes.IRETURN));
                cn.methods.add(h);
            }
            // Its <clinit> is the JVM's. The hash collections' (reviewed) write only static finals: an Unsafe offset,
            // a sentinel object, the processors' count, by which idle loaders are kept apart (Program.takeLoader). So a
            // reused loader may keep what they wrote. Statics that aren't final and that it doesn't write (Collections.shuffle's Random) are set back.
            // It runs once per loader, so what it calls of the run (a stream's AbstractTask asks the run's common pool
            // for its parallelism) takes no step: else a run on new classes would take steps a reused run doesn't.
            // And the JVM holds the class's initialisation lock: no switching threads until it is done.
            for (MethodNode m : cn.methods) {
                if (m.name.equals("<clinit>") && m.instructions.size() > 0) {
                    wrap(
                            cn,
                            m,
                            false,
                            () -> just(hook(ClassesRt.class, "copyClinitEnter", "()V")),
                            () -> just(hook(ClassesRt.class, "copyClinitExit", "()V")));
                }
            }
            inits.statics(
                    cn,
                    StaticInits.initialiserWritesPlainStatics(cn),
                    dynamic,
                    f -> StaticInits.setOnceByInitialiser(cn, f.name));
            Lambdas.lambdas(cn, dynamic);
            CopyBlocking.resumes(cn);
            return write(cn, stateless);
        }
        if (cn.name.startsWith(Program.SURROGATE)
                && Program.replaced(cn.name.substring(Program.SURROGATE.length()))
                && !Program.standInAsProgram(cn.name)) {
            // A stand-in of the sandbox's own: its calls go to the machine directly, so it runs as written. (Not the
            // references, nor the asynchronous channels: they are written as a program is, with monitors, waits and
            // threads of their own.)
            // Its <clinit> is the JVM's. The hash collections' (reviewed) write only static finals: an Unsafe offset,
            // a sentinel object, the processors' count, nothing of a run, so a reused loader may keep what they wrote.
            inits.statics(cn, StaticInits.hasPlainStatics(cn), dynamic);
            Lambdas.lambdas(cn, dynamic);
            return write(cn, stateless);
        }
        if (cn.name.startsWith(Program.SURROGATE)) {
            // JDK plumbing such as jdk.internal.access's interfaces: unreachable from a copy outside java.base, and
            // only ever used by the JDK's own wiring, which copies take no part in.
            int before = cn.interfaces.size();
            cn.interfaces.removeIf(i -> !facts.typeAccessible(i));
            if (cn.interfaces.size() != before) {
                cn.signature = null;
            }
            if ("jdk/internal/vm/ThreadContainer".equals(cn.superName)) {
                // A thread container (ThreadPerTaskExecutor): only the JDK's own wiring and tools look at one, and its
                // registration and starts are the run's already (surrogateSpecialCase). A plain object, so it can load.
                cn.superName = "java/lang/Object";
                cn.signature = null;
                for (MethodNode m : cn.methods) {
                    for (AbstractInsnNode insn : m.instructions.toArray()) {
                        if (insn instanceof MethodInsnNode call
                                && call.getOpcode() == Opcodes.INVOKESPECIAL
                                && call.name.equals("<init>")
                                && call.owner.equals("jdk/internal/vm/ThreadContainer")) {
                            for (Type a : Type.getArgumentTypes(call.desc)) {
                                m.instructions.insertBefore(
                                        call, new InsnNode(a.getSize() == 2 ? Opcodes.POP2 : Opcodes.POP));
                            }
                            call.owner = "java/lang/Object";
                            call.desc = "()V";
                        }
                    }
                }
            }
        }
        // The statics the JDK reads by their modifiers stay final, written by a <clinit> of the JVM's (KeptStatics).
        Set<String> kept = new java.util.HashSet<>();
        MethodNode keptInit = null;
        if (ctx.initModelled() && !ctx.isInterface()) {
            for (MethodNode m : cn.methods) {
                if (m.name.equals("<clinit>")) {
                    keptInit = KeptStatics.split(cn, m, kept);
                }
            }
        }

        if (ctx.isLogging()) {
            logging.recorded(cn);
        }
        if (ctx.isSurrogate() && !ctx.isLogging()) {
            copies.eraseUnnameable(cn);
        }
        if (cn.name.equals(Surrogates.TLR_SURROGATE)) {
            // From JDK 25 Striped64 reaches a thread's probe through SharedSecrets' JavaUtilConcurrentTLRAccess, which
            // a copy outside java.base can't: its copy calls the copy of ThreadLocalRandom's own methods instead
            // (surrogateSpecialCase), from another package.
            for (MethodNode m : cn.methods) {
                if (m.name.equals("getProbe") && m.desc.equals("()I")
                        || m.name.equals("advanceProbe") && m.desc.equals("(I)I")) {
                    m.access = (m.access & ~(Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED)) | Opcodes.ACC_PUBLIC;
                }
            }
        }
        Map<AbstractInsnNode, MethodNode> given =
                ctx.isSurrogate() || ctx.atCalls() ? Map.of() : jdk.arraysGenerated(cn);
        List<MethodNode> references = lambdas.methodReferences(cn);
        for (MethodNode m : cn.methods) {
            if (m.instructions.size() > 0) {
                rewrite(cn, m);
            }
        }
        given.forEach((returns, m) -> jdk.generatedGiven(m, returns));
        for (MethodNode m : references) {
            seams.cross(cn, m);
            rewrite(cn, m);
            cn.methods.add(m);
        }
        if (ctx.initModelled()) {
            program.initialisers.add(cn.name.replace('/', '.'));
            if (ctx.isSurrogate() || ctx.isInterface()) {
                program.unsteppedInitialisers.add(cn.name.replace('/', '.'));
            }
            // The class's initialisation is the run's (JLS 12.4.2, with a lock it sees and steps inside): the JVM's
            // <clinit> goes, its body becomes a method the run calls at the class's first active use. Its static
            // finals are then written outside <clinit>, which the JVM allows only of fields that aren't final.
            for (MethodNode m : cn.methods) {
                if (m.name.equals("<clinit>")) {
                    m.name = INIT_BODY;
                    m.access = Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC;
                }
            }
            for (FieldNode f : cn.fields) {
                if (!ctx.isInterface() // Its fields can't be: they are written by InterfacesRt.
                        && (f.access & (Opcodes.ACC_STATIC | Opcodes.ACC_FINAL))
                                == (Opcodes.ACC_STATIC | Opcodes.ACC_FINAL)
                        && f.value == null
                        && !kept.contains(f.name)) {
                    f.access &= ~Opcodes.ACC_FINAL;
                    program.unfinalled.add(cn.name.replace('/', '.') + "." + f.name);
                }
            }
            if (keptInit != null) {
                cn.methods.add(keptInit);
            }
        }
        cn.methods.addAll(ctx.helpers());
        inits.statics(cn, !ctx.initModelled(), dynamic);
        Lambdas.lambdas(cn, dynamic);
        posixSeparators(cn);
        if (!ctx.isSurrogate()) {
            objectInputStreams(cn);
            replacedInStreams(cn);
            byName(cn);
        }
        if (facts.inheritsIdentityHash(cn)) {
            // Object.hashCode is the JVM's, different in every run; JDK code (HashMap, toString) calls it virtually,
            // so an override here is what everyone sees: a hash from the object's name, the same in every run.
            MethodNode h = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_SYNTHETIC, "hashCode", "()I", null, null);
            h.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
            h.instructions.add(hook(SeedsRt.class, "identityHashCode", "(Ljava/lang/Object;)I"));
            h.instructions.add(new InsnNode(Opcodes.IRETURN));
            cn.methods.add(h);
        }
        if (ctx.atCalls()) {
            CopyBlocking.resumes(cn);
        }
        return write(cn, stateless);
    }

    /** The class, its uses of host classes it may not use refused ({@link #statelessUses}). */
    private static byte[] write(ClassNode cn, List<Runnable> stateless) {
        stateless.forEach(Runnable::run);
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cn.accept(writer);
        return writer.toByteArray();
    }

    /**
     * A field of a class that isn't there (an optional library's) becomes an {@code Object} in the run: it can only hold
     * null. The JVM never looks for that class, but reflection does, for all of a class's fields at once, and that is how a
     * run reaches any of them. The type it had stays as the field's signature, by which the program's own reflection fails
     * as on a JVM ({@code Reflection.classGetDeclaredFields}).
     */
    private void absentTypes(ClassNode cn) {
        for (FieldNode f : cn.fields) {
            if (absent(Type.getType(f.desc))) {
                f.signature = f.desc;
                f.desc = "Ljava/lang/Object;";
            }
        }
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode insn : m.instructions) {
                if (insn instanceof FieldInsnNode f && absent(Type.getType(f.desc))) {
                    if (f.getOpcode() == Opcodes.GETFIELD || f.getOpcode() == Opcodes.GETSTATIC) {
                        // Null passes, without a look for the class.
                        m.instructions.insert(
                                f,
                                new TypeInsnNode(
                                        Opcodes.CHECKCAST, Type.getType(f.desc).getInternalName()));
                    }
                    f.desc = "Ljava/lang/Object;";
                }
            }
        }
    }

    /**
     * Whether a type is a class, or an array of one, that is neither the program's, the JDK's nor the defining loader's.
     * One that only another loader has is taken to be there: then a use of the field still fails, and says so.
     */
    private boolean absent(Type type) {
        Type of = type.getSort() == Type.ARRAY ? type.getElementType() : type;
        return of.getSort() == Type.OBJECT
                && !of.getInternalName().startsWith("java/")
                && !of.getInternalName().startsWith("determino/")
                && program.named(of.getClassName()) != Program.Named.CLASS
                && !definer.test(of.getInternalName());
    }

    /** While a class is rewritten as a loader of the program's own defines it: whether that loader has a class. */
    private java.util.function.Predicate<String> definer = name -> false;

    /**
     * A class the program defines at run time from bytes ({@link #definesClass}): rewritten like one it loads, its
     * own fields known from these bytes, not from a class file of its name (there may be none, or another: a hidden
     * class has its template's name), which stays what other classes are rewritten against.
     */
    byte[] rewriteDefined(byte[] classFile, String name, java.util.function.Predicate<String> definer) {
        ClassNode cn = new ClassNode();
        new ClassReader(classFile)
                .accept(
                        new ClassRemapper(cn, surrogateNames),
                        ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return facts.whileDefining(cn, () -> {
            ctx.defineAs(name);
            this.definer = definer;
            try {
                return registered(rewrite(classFile), name);
            } finally {
                ctx.defineAs(null);
                this.definer = n -> false;
            }
        });
    }

    /**
     * A defined class, made to register itself under its sites' name as it initialises, before anything else (its
     * fields are reached through it): {@code ClassesRt.classDefined(MethodHandles.lookup(), name)}, the lookup being on
     * the class itself, hidden or not, whatever its class file's version.
     */
    private static byte[] registered(byte[] classFile, String name) {
        ClassNode cn = new ClassNode();
        new ClassReader(classFile).accept(cn, 0);
        MethodNode clinit = null;
        for (MethodNode m : cn.methods) {
            if (m.name.equals("<clinit>")) {
                clinit = m;
            }
        }
        if (clinit == null) {
            clinit = new MethodNode(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
            clinit.instructions.add(new InsnNode(Opcodes.RETURN));
            cn.methods.add(clinit);
        }
        InsnList code = new InsnList();
        code.add(new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                "java/lang/invoke/MethodHandles",
                "lookup",
                "()Ljava/lang/invoke/MethodHandles$Lookup;",
                false));
        code.add(new LdcInsnNode(name));
        code.add(hook(ClassesRt.class, "classDefined", "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;)V"));
        clinit.instructions.insert(code);
        cn.visitAttribute(new RewrittenMark());
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cn.accept(writer);
        return writer.toByteArray();
    }

    /** On a defined class's file: these bytes are rewritten, whoever hands them on to the JVM ({@link #isRewritten}). */
    private static final class RewrittenMark extends org.objectweb.asm.Attribute {
        static final String NAME = "nz.rd.determino.Rewritten";

        RewrittenMark() {
            super(NAME);
        }

        @Override
        protected org.objectweb.asm.ByteVector write(
                ClassWriter writer, byte[] code, int length, int maxStack, int maxLocals) {
            return new org.objectweb.asm.ByteVector();
        }
    }

    /** Whether a class file is one that {@link #rewriteDefined} made. */
    static boolean isRewritten(ClassReader reader) {
        boolean[] found = {false};
        reader.accept(
                new org.objectweb.asm.ClassVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitAttribute(org.objectweb.asm.Attribute attribute) {
                        found[0] |= attribute.type.equals(RewrittenMark.NAME);
                    }
                },
                ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return found[0];
    }

    private static final String OBJECT_INPUT = "java/io/ObjectInputStream";
    private static final String RUN_OBJECT_INPUT = "nz/rd/determino/internal/sandbox/RunObjectInputStream";

    /**
     * A run is a POSIX machine: {@code File.separator} and {@code File.pathSeparator}, read by the run's code, are "/"
     * and ":". They are the host's ({@code java.io.File}'s statics, outside), so on a host whose aren't (Windows)
     * the reads become the constants. Elsewhere they already are, and nothing changes.
     */
    static void posixSeparators(ClassNode cn) {
        if (java.io.File.separatorChar == '/' && java.io.File.pathSeparatorChar == ':') {
            return;
        }
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode insn : m.instructions.toArray()) {
                if (insn instanceof FieldInsnNode f
                        && f.getOpcode() == Opcodes.GETSTATIC
                        && f.owner.equals("java/io/File")) {
                    Object value =
                            switch (f.name + f.desc) {
                                case "separatorCharC" -> (int) '/';
                                case "separatorLjava/lang/String;" -> "/";
                                case "pathSeparatorCharC" -> (int) ':';
                                case "pathSeparatorLjava/lang/String;" -> ":";
                                default -> null;
                            };
                    if (value != null) {
                        m.instructions.set(f, new org.objectweb.asm.tree.LdcInsnNode(value));
                    }
                }
            }
        }
    }

    /**
     * The program's {@code ObjectInputStream}s, made by it or extending it, are {@link RunObjectInputStream}s, which
     * read a JDK class the run copies as its copy: {@code new ObjectInputStream(in)}, and a subclass's superclass and
     * its constructors' call. Not the types it names (a {@code readObject(ObjectInputStream)} stays one).
     */
    static void objectInputStreams(ClassNode cn) {
        boolean subclass = OBJECT_INPUT.equals(cn.superName);
        if (subclass) {
            cn.superName = RUN_OBJECT_INPUT;
        }
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode insn : m.instructions) {
                if (insn instanceof TypeInsnNode t && t.getOpcode() == Opcodes.NEW && t.desc.equals(OBJECT_INPUT)) {
                    t.desc = RUN_OBJECT_INPUT;
                } else if (insn instanceof MethodInsnNode call
                        && call.getOpcode() == Opcodes.INVOKESPECIAL
                        && call.name.equals("<init>")
                        && call.owner.equals(OBJECT_INPUT)) {
                    call.owner = RUN_OBJECT_INPUT;
                }
            }
        }
    }

    /** What an {@code ObjectOutputStream.replaceObject} of the program's returns goes to the JDK's code: {@link SeamsRt#toStream}. */
    private void replacedInStreams(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            if (m.name.equals("replaceObject")
                    && m.desc.equals("(Ljava/lang/Object;)Ljava/lang/Object;")
                    && (m.access & Opcodes.ACC_STATIC) == 0
                    && facts.isA(cn.superName, "java/io/ObjectOutputStream")) {
                for (AbstractInsnNode insn : m.instructions.toArray()) {
                    if (insn.getOpcode() == Opcodes.ARETURN) {
                        m.instructions.insertBefore(
                                insn, hook(SeamsRt.class, "toStream", "(Ljava/lang/Object;)Ljava/lang/Object;"));
                    }
                }
            }
        }
    }

    /** Whether {@code call}, a constructor call in a constructor, is on {@code this}: no {@code NEW} of its class is open. */
    private static boolean superCall(MethodNode m, MethodInsnNode call) {
        int open = 0;
        for (AbstractInsnNode insn = m.instructions.getFirst(); insn != call; insn = insn.getNext()) {
            if (insn instanceof TypeInsnNode t && t.getOpcode() == Opcodes.NEW && t.desc.equals(call.owner)) {
                open++;
            } else if (insn instanceof MethodInsnNode c
                    && c.getOpcode() == Opcodes.INVOKESPECIAL
                    && c.name.equals("<init>")
                    && c.owner.equals(call.owner)) {
                open--;
            } else if (insn instanceof MethodInsnNode c
                    && c.owner.equals("nz/rd/determino/internal/sandbox/SocketsRt")
                    && c.name.equals("socketAddress")) {
                open--; // One rewritten already.
            }
        }
        return open == 0;
    }

    /**
     * A thread made in the run takes, as on a JVM, what the thread making it has: its group (unless given one), its
     * daemon status and its priority (capped by the group). The host's constructor takes them from the carrier, so
     * after it (a {@code new Thread(..)}, or {@code super(..)} in a subclass's constructor) the run's are put in
     * ({@code ThreadsRt.threadMade}). A {@code new ThreadGroup(name)} goes under the making thread's group, not the
     * carrier's. NEWs and constructor calls are paired by a stack, as the bytecode nests them.
     */
    private void threadConstructions(MethodNode m) {
        ArrayDeque<String> open = new ArrayDeque<>();
        for (AbstractInsnNode insn : m.instructions.toArray()) {
            if (insn.getOpcode() == Opcodes.NEW) {
                open.push(((TypeInsnNode) insn).desc);
                continue;
            }
            if (!(insn instanceof MethodInsnNode call)
                    || call.getOpcode() != Opcodes.INVOKESPECIAL
                    || !call.name.equals("<init>")) {
                continue;
            }
            boolean made = !open.isEmpty() && open.peek().equals(call.owner);
            if (made) {
                open.pop();
            }
            if (call.owner.equals("java/lang/ThreadGroup") && call.desc.equals("(Ljava/lang/String;)V")) {
                InsnList before = new InsnList();
                before.add(hook(ThreadsRt.class, "currentThreadGroup", "()Ljava/lang/ThreadGroup;"));
                before.add(new InsnNode(Opcodes.SWAP));
                m.instructions.insertBefore(call, before);
                call.desc = "(Ljava/lang/ThreadGroup;Ljava/lang/String;)V";
            } else if (call.owner.equals("java/lang/Thread") && (made || m.name.equals("<init>"))) {
                InsnList after = new InsnList();
                after.add(made ? new InsnNode(Opcodes.DUP) : new VarInsnNode(Opcodes.ALOAD, 0));
                after.add(hook(ThreadsRt.class, "threadMade", "(Ljava/lang/Thread;)V"));
                m.instructions.insert(call, after);
            }
        }
    }

    /** Thread constructors that name the thread from the host's counter, and the ones that take the name instead. */
    private static final Map<String, String> UNNAMED_THREAD = Map.of(
            "()V", "(Ljava/lang/String;)V",
            "(Ljava/lang/Runnable;)V", "(Ljava/lang/Runnable;Ljava/lang/String;)V",
            "(Ljava/lang/ThreadGroup;Ljava/lang/Runnable;)V",
                    "(Ljava/lang/ThreadGroup;Ljava/lang/Runnable;Ljava/lang/String;)V");

    /**
     * Constructors that take something from the host and so differ run to run: {@code new Random()} and
     * {@code new SplittableRandom()} (a seed from the host's clock and a JVM-wide counter) get a seed of the run's;
     * an unnamed {@code Thread} (named from a JVM-wide counter) gets the next name of the run's.
     */
    private boolean seededConstructor(MethodNode m, MethodInsnNode call) {
        String seeded = (call.owner.equals("java/util/Random") || call.owner.equals("java/util/SplittableRandom"))
                        && call.desc.equals("()V")
                ? "(J)V"
                : null;
        if (seeded != null) {
            m.instructions.insertBefore(call, hook(SeedsRt.class, "randomSeed", "()J"));
            call.desc = seeded;
            return true;
        }
        String named = call.owner.equals("java/lang/Thread") ? UNNAMED_THREAD.get(call.desc) : null;
        if (named != null) {
            m.instructions.insertBefore(call, hook(ThreadsRt.class, "nextThreadName", "()Ljava/lang/String;"));
            call.desc = named;
            return true;
        }
        return false;
    }

    /** The calls of the method being rewritten on builders and the like that threads may share ({@link OutsideUses}). */
    private Set<AbstractInsnNode> sharedOutside = Set.of();

    private void rewrite(ClassNode cn, MethodNode m) {
        ReferenceSources.busy();
        // In a constructor, `this` can't be handed to a hook before its own constructor call: writes to its fields are
        // left alone until then (it can't be read). Another object's fields can (super(other.x)), as anywhere.
        Set<AbstractInsnNode> beforeThis =
                m.name.equals("<init>") ? FieldSites.writesToThisBeforeItsConstructor(cn, m) : Set.of();
        if (ctx.isSurrogate()) {
            copies.bridgeConstructors(m, false);
        }
        threadConstructions(m);
        // A program class not stepped inside (steps=AT_CALLS): rewritten as a copy not stepped inside is, where it
        // waits (CopyBlocking), with the program's own hooks (time, hashes, threads, I/O, faults, class
        // initialisation). Its own fields, arrays, locks and loops are no steps.
        boolean atCalls = ctx.atCalls();
        boolean storesToArrays = Crossings.mayStoreToArrays(m); // As it is written: a hook is a call too.
        DependencySites dependencies = new DependencySites(ctx, cn, m);
        atomics.indexed = dependencies::isIndexed;
        Set<AbstractInsnNode> newAndStored = atCalls ? Set.of() : NewObjects.stored(cn, m);
        Map<AbstractInsnNode, Type> elementTypes = FieldSites.elementTypes(cn, m);
        sharedOutside = atCalls || ctx.isSurrogate() ? Set.of() : OutsideUses.shared(cn.name, m); // As it is written.
        Map<AbstractInsnNode, String> monitorHooks = atCalls ? Map.of() : monitors.monitorHooks(cn, m);
        if (!ctx.isSurrogate()) {
            randoms.secureRandoms(m);
        }
        Map<AbstractInsnNode, Integer> siteOf = new IdentityHashMap<>();
        accessSites.clear();
        LoopHooks.Counts counts = LoopHooks.counts(m);
        int ordinal = 0;
        String simple = cn.name.substring(cn.name.lastIndexOf('/') + 1);
        boolean init = m.name.equals("<init>");
        boolean writesOwnVolatile = init && writesOwnVolatileField(cn, m); // Before its PUTFIELDs are rewritten.
        boolean surrogate = ctx.isSurrogate();
        int pendingNew = 0;
        int line = 0;
        // Sandbox.pendingLoads: the loads that may be left pending, each resolved before the end of its window.
        Map<AbstractInsnNode, List<PendingLoads.Window>> resolveAt = atCalls ? Map.of() : fields.pendingWindows(cn, m);
        // Where a path from a coarsened block leaves before the next block on its monitor: the monitor kept goes.
        // Before the first instruction there, after its label, line and frame, so a jump there runs it too. Found
        // now, as the rewrite may replace that instruction.
        Set<AbstractInsnNode> coarsenedEnd = atCalls ? Set.of() : monitors.takeCoarsenedEnds();
        String inMethod = simple + "." + Lambdas.written(m.name) + ":";
        for (AbstractInsnNode insn : m.instructions.toArray()) {
            List<PendingLoads.Window> resolving = resolveAt.get(insn);
            if (resolving != null) {
                fields.resolvePending(m, insn, resolving);
            }
            if (coarsenedEnd.contains(insn)) {
                m.instructions.insertBefore(insn, hook(MonitorsRt.class, "coarsenedEnd", "()V"));
            }
            if (insn instanceof LineNumberNode l) {
                line = l.line;
                continue;
            }
            if (insn instanceof LabelNode && counts.marks().contains(insn)) {
                continue; // A count's bounds (counts): not the program's, so no ordinal.
            }
            String where = inMethod + line;
            ordinal++;
            if ((insn.getOpcode() == Opcodes.NEW
                    || insn.getOpcode() == Opcodes.NEWARRAY
                    || insn.getOpcode() == Opcodes.ANEWARRAY
                    || insn.getOpcode() == Opcodes.MULTIANEWARRAY)) {
                // Where an allocation may fail (only if the scenario injects faults): the program's, and the JDK's code
                // inside, whose own handling of an OutOfMemoryError is as much the program's behaviour.
                String what = insn instanceof TypeInsnNode t
                        ? t.desc.substring(t.desc.lastIndexOf('/') + 1)
                        : insn instanceof MultiANewArrayInsnNode a ? a.desc : "an array";
                InsnList before = new InsnList();
                before.add(new LdcInsnNode(sites.call(what, what, where, ctx.className())));
                before.add(hook(FaultsRt.class, "allocation", "(I)V"));
                if (newAndStored.contains(insn)) {
                    before.add(hook(JdkCallsRt.class, "newObject", "()V"));
                }
                if (!cn.name.startsWith(Hooks.GC.substring(0, Hooks.GC.lastIndexOf('/')))) {
                    // And where a collection may happen, if the scenario has a collector: what it clears goes to
                    // the run's Reference Handler, which is guest code.
                    before.add(new MethodInsnNode(Opcodes.INVOKESTATIC, Hooks.GC, "point", "()V", false));
                }
                m.instructions.insert(insn, before); // After: a stack map frame may name the NEW by its offset.
            }
            inits.initialisation(cn, m, insn);
            if (atCalls && CopyBlocking.instruction(m, insn)) {
                continue; // Where it waits, the run's.
            }
            switch (insn.getOpcode()) {
                case Opcodes.NEW -> pendingNew++;
                case Opcodes.MONITORENTER, Opcodes.MONITOREXIT -> monitors.monitor(m, insn, monitorHooks);
                case Opcodes.GETFIELD, Opcodes.PUTFIELD, Opcodes.GETSTATIC, Opcodes.PUTSTATIC -> {
                    FieldInsnNode f = (FieldInsnNode) insn;
                    boolean isStatic = insn.getOpcode() == Opcodes.GETSTATIC || insn.getOpcode() == Opcodes.PUTSTATIC;
                    if (!beforeThis.contains(insn)) {
                        int site = fields.field(m, f, isStatic, where, ordinal);
                        if (site >= 0) {
                            siteOf.put(insn, site);
                        }
                    }
                }
                case Opcodes.IALOAD,
                        Opcodes.LALOAD,
                        Opcodes.FALOAD,
                        Opcodes.DALOAD,
                        Opcodes.AALOAD,
                        Opcodes.BALOAD,
                        Opcodes.CALOAD,
                        Opcodes.SALOAD,
                        Opcodes.IASTORE,
                        Opcodes.LASTORE,
                        Opcodes.FASTORE,
                        Opcodes.DASTORE,
                        Opcodes.AASTORE,
                        Opcodes.BASTORE,
                        Opcodes.CASTORE,
                        Opcodes.SASTORE -> {
                    if (!ctx.unsteppedArrays() && !atCalls) { // The JVM's own load or store, unseen.
                        siteOf.put(insn, fields.element(m, insn, elementTypes.get(insn), where, ordinal));
                    }
                }
                case Opcodes.LDC -> {
                    if (!surrogate && ((LdcInsnNode) insn).cst instanceof Handle h && h.getTag() <= Opcodes.H_PUTSTATIC) {
                        String handle = "Ljava/lang/invoke/MethodHandle;"; // On a field, as Lookup.findGetter's.
                        if (h.getTag() == Opcodes.H_GETFIELD || h.getTag() == Opcodes.H_GETSTATIC) {
                            InsnList getter = new InsnList();
                            getter.add(new LdcInsnNode(Type.getObjectType(h.getOwner())));
                            getter.add(new LdcInsnNode(h.getName()));
                            getter.add(hook(
                                    HandlesRt.class,
                                    "getter",
                                    "(" + handle + "Ljava/lang/Class;Ljava/lang/String;)" + handle));
                            m.instructions.insert(insn, getter);
                        } else {
                            m.instructions.insert(insn, hook(HandlesRt.class, "onMemory", "(" + handle + ")" + handle));
                        }
                    }
                }
                case Opcodes.INVOKEDYNAMIC -> {
                    // A generated Unsafe facade (a library's own UnsafeApi class): each method is a call site whose
                    // bootstrap,
                    // in the class itself, finds jdk.internal.misc.Unsafe's method of the same name. It is that call,
                    // made as one, and the sandbox sees it.
                    InvokeDynamicInsnNode indy = (InvokeDynamicInsnNode) insn;
                    if (!surrogate && !atCalls && indy.bsm.getOwner().equals("java/lang/invoke/StringConcatFactory")) {
                        if (sharedOutside.contains(indy)) {
                            jdk.outsideJoined(m, indy, where);
                        }
                        jdk.sharedGiven(m, indy, "java/lang/String", "+", indy.desc, where);
                    }
                    if (!surrogate && indy.bsm.getOwner().equals("java/lang/runtime/ObjectMethods")) {
                        lambdas.recordMethod(indy, where);
                    }
                    if (indy.bsm.getTag() == Opcodes.H_INVOKESTATIC
                            && indy.bsm.getName().startsWith("bootstrap")
                            && indy.desc.startsWith("(L" + AtomicCalls.INTERNAL_UNSAFE + ";")) {
                        String rest = "(" + indy.desc.substring(("(L" + AtomicCalls.INTERNAL_UNSAFE + ";").length());
                        MethodInsnNode call = new MethodInsnNode(
                                Opcodes.INVOKEVIRTUAL, AtomicCalls.INTERNAL_UNSAFE, indy.name, rest, false);
                        m.instructions.set(indy, call);
                        atomics.internalUnsafe(m, call);
                    }
                }
                case Opcodes.INVOKESPECIAL, Opcodes.INVOKEVIRTUAL, Opcodes.INVOKEINTERFACE, Opcodes.INVOKESTATIC -> {
                    MethodInsnNode call = (MethodInsnNode) insn;
                    boolean fresh = false;
                    if (call.name.equals("<init>")) {
                        if (pendingNew > 0) {
                            pendingNew--;
                            fresh = true;
                        }
                    }
                    if (!surrogate
                            && call.owner.equals("java/lang/Class")
                            && call.name.equals("forName")
                            && call.desc.equals("(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;")) {
                        m.instructions.set(
                                call,
                                hook(ClassesRt.class, "forName", call.desc)); // Initialised, if at all, by the run.
                    } else {
                        AbstractInsnNode next = atCalls && Crossings.storesForCaller(call) ? call.getNext() : null;
                        call(cn, m, call, where);
                        if (next != null) {
                            m.instructions.insertBefore(next, hook(CrossingsRt.class, "storedForOutside", "()V"));
                        }
                        if (!atCalls) {
                            dependencies.called(call, where, ordinal);
                        }
                    }
                    if (fresh && call.getNext() != null && faults.hostErrorMade(call.owner)) {
                        // A new OutOfMemoryError is the run's own, marked so
                        // (FaultsRt.made): one a handler catches that wasn't so marked was the host JVM's
                        // (hostErrors). After the constructor, with the new object on the stack as before.
                        InsnList made = new InsnList();
                        made.add(new InsnNode(Opcodes.DUP));
                        made.add(hook(FaultsRt.class, "made", "(Ljava/lang/Throwable;)V"));
                        m.instructions.insert(call, made);
                    }
                }
                default -> {}
            }
        }
        faults.hostErrors(m);
        if (!atCalls) {
            siteOf.putAll(accessSites);
            dependencies.record(siteOf, simple);
            loops.add(m, simple, counts);
        } else {
            unsteppedLoops(cn, m, simple);
        }
        if (program.rewriting.entryFaults() && !surrogate) {
            // Where a StackOverflowError may strike (entering a method) or a static initialiser fail, if the scenario
            // injects them.
            InsnList entry = new InsnList();
            entry.add(new LdcInsnNode(
                    sites.call(cn.name.replace('/', '.'), m.name, simple + "." + m.name, ctx.className())));
            entry.add(hook(FaultsRt.class, m.name.equals("<clinit>") ? "classInit" : "methodEntry", "(I)V"));
            m.instructions.insert(entry);
        }
        if (!surrogate
                && !program.rewriting.faultPoints().isEmpty()
                && !m.name.equals("<clinit>")
                && (m.access & Opcodes.ACC_ABSTRACT) == 0
                && (program.rewriting.faultPoints().contains(cn.name.replace('/', '.') + "#" + m.name)
                        || program.rewriting.faultPoints().contains(cn.name.replace('/', '.') + "#*"))) {
            faults.faultPoint(cn, m);
        }
        if (!surrogate
                && !program.rewriting.probes().isEmpty()
                && !m.name.equals("<clinit>")
                && (m.access & Opcodes.ACC_ABSTRACT) == 0
                && (program.rewriting.probes().contains(cn.name.replace('/', '.') + "#" + m.name)
                        || program.rewriting.probes().contains(cn.name.replace('/', '.') + "#*"))) {
            faults.probe(cn, m);
        }
        crossings.methodEnds(cn, m, storesToArrays);
        if (program.rewriting.collected()) {
            collector.collected(cn, m);
        }
        if ((m.access & Opcodes.ACC_SYNCHRONIZED) != 0) {
            if (atCalls) {
                CopyBlocking.synchronizedMethod(cn, m);
            } else {
                monitors.synchronizedMethod(cn, m);
            }
        }
        if (init && program.rewriting.collected() && facts.finalizesItself(cn.name)) {
            for (AbstractInsnNode insn : m.instructions.toArray()) {
                if (insn.getOpcode() == Opcodes.RETURN) {
                    m.instructions.insertBefore(insn, new VarInsnNode(Opcodes.ALOAD, 0));
                    m.instructions.insertBefore(insn, hook(HeapRt.class, "constructed", "(Ljava/lang/Object;)V"));
                }
            }
        }
        if (init && !atCalls && declaresFinalInstanceFields(cn)) {
            // The end of a constructor: the final fields its class declares freeze (JLS 17.5).
            for (AbstractInsnNode insn : m.instructions.toArray()) {
                if (insn.getOpcode() == Opcodes.RETURN) {
                    InsnList freeze = new InsnList();
                    freeze.add(new VarInsnNode(Opcodes.ALOAD, 0));
                    freeze.add(new LdcInsnNode(ctx.ownerName(cn.name)));
                    freeze.add(hook(MemoryRt.class, "freeze", "(Ljava/lang/Object;Ljava/lang/String;)V"));
                    m.instructions.insertBefore(insn, freeze);
                }
            }
        } else if (!atCalls && writesOwnVolatile) {
            // The end of a constructor that wrote a volatile field: HotSpot's PPC64 port puts a barrier there too
            // (parse1.cpp, support_IRIW_for_not_multiple_copy_atomic_cpu). The model says whether it has one.
            for (AbstractInsnNode insn : m.instructions.toArray()) {
                if (insn.getOpcode() == Opcodes.RETURN) {
                    m.instructions.insertBefore(insn, hook(MemoryRt.class, "volatileConstructorEnd", "()V"));
                }
            }
        }
        if ((m.access & Opcodes.ACC_STATIC) != 0 && !m.name.equals("<clinit>") || m.name.equals("<init>")) {
            // A constructor or static method may be called from where nobody rewrote the call (reflection, the
            // JDK's own code): its class is initialised on the way in, all the same; and one with no initialiser of
            // its own is used by the run all the same (ClassInit.used).
            InsnList entry = new InsnList();
            entry.add(new LdcInsnNode(Type.getObjectType(cn.name)));
            entry.add(hook(ClassesRt.class, "initialise", "(Ljava/lang/Class;)V"));
            m.instructions.insert(entry);
        }
        if (m.name.equals("<clinit>") && !ctx.isSurrogate() && ctx.isInterface()) {
            program.interfaceInitialisers.add(cn.name.replace('/', '.'));
            for (MethodNode d : cn.methods) {
                if ((d.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_STATIC)) == 0) {
                    program.initialisedWithClasses.add(cn.name.replace('/', '.'));
                }
            }
        }
        if (loaders.loadsClasses(cn, m)) {
            wrap(
                    cn,
                    m,
                    true,
                    () -> LoaderCalls.loading(m, "loadingEnter"),
                    () -> LoaderCalls.loading(m, "loadingExit"));
        }
        if (m.name.equals("<clinit>") && !ctx.initModelled()) {
            // The JVM holds the class's initialisation lock here: no switching threads until it is done.
            wrap(cn, m, false, () -> just(hook(ClassesRt.class, "clinitEnter", "()V")), () -> {
                InsnList exit = new InsnList();
                exit.add(new LdcInsnNode(cn.name.replace('/', '.')));
                exit.add(hook(ClassesRt.class, "clinitExit", "(Ljava/lang/String;)V"));
                return exit;
            });
        }
    }

    /**
     * Each loop of a program class not stepped inside, which takes no step: a count at its back edge
     * ({@link JdkCallsRt#unsteppedLoop}), so that one that waits for another thread, which can't run, ends the run
     * saying so, not hanging it.
     */
    private void unsteppedLoops(ClassNode cn, MethodNode m, String simple) {
        Map<LabelNode, Integer> at = new IdentityHashMap<>();
        int i = 0;
        int line = 0;
        Map<LabelNode, Integer> lines = new IdentityHashMap<>();
        for (AbstractInsnNode insn : m.instructions) {
            if (insn instanceof LineNumberNode l) {
                line = l.line;
            }
            if (insn instanceof LabelNode label) {
                at.put(label, i);
                lines.put(label, line);
            }
            i++;
        }
        i = 0;
        for (AbstractInsnNode insn : m.instructions.toArray()) {
            if (insn instanceof JumpInsnNode jump && at.getOrDefault(jump.label, Integer.MAX_VALUE) < i) {
                InsnList count = new InsnList();
                String where = simple + "." + m.name + ":" + lines.get(jump.label);
                count.add(new LdcInsnNode(sites.call(cn.name.replace('/', '.'), m.name, where, ctx.className())));
                count.add(hook(JdkCallsRt.class, "unsteppedLoop", "(I)V"));
                m.instructions.insertBefore(jump, count);
            }
            i++;
        }
    }

    /**
     * Whether constructor {@code m} has a {@code putfield} of a volatile instance field its class declares. (HotSpot
     * counts a volatile field of any object; one of another class is missed here: on the weak side, for POWER.)
     */
    private static boolean writesOwnVolatileField(ClassNode cn, MethodNode m) {
        java.util.Set<String> volatiles = new java.util.HashSet<>();
        for (FieldNode f : cn.fields) {
            if ((f.access & Opcodes.ACC_VOLATILE) != 0 && (f.access & Opcodes.ACC_STATIC) == 0) {
                volatiles.add(f.name);
            }
        }
        if (volatiles.isEmpty()) {
            return false;
        }
        for (AbstractInsnNode insn : m.instructions) {
            if (insn.getOpcode() == Opcodes.PUTFIELD
                    && insn instanceof FieldInsnNode f
                    && f.owner.equals(cn.name)
                    && volatiles.contains(f.name)) {
                return true;
            }
        }
        return false;
    }

    private static boolean declaresFinalInstanceFields(ClassNode cn) {
        for (FieldNode f : cn.fields) {
            if ((f.access & Opcodes.ACC_FINAL) != 0 && (f.access & Opcodes.ACC_STATIC) == 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * The program's calls that find a class by its name, or check one by it: by the hook of the same name ({@link
     * ClassesRt}, {@link LinkageRt}), which knows a copy of a JDK class goes by the JDK's name ({@link
     * Program#isCopy}). {@code ClassLoader.loadClass} and {@code Lookup.findClass}: a JDK class the run copies is the
     * run's copy. {@code Proxy.newProxyInstance}: {@code Proxy} checks each interface (and its methods' types) is what
     * its loader finds by its {@code getName}, and writes that name into the proxy's class; {@code MethodHandleProxies}
     * makes such a proxy, or class. Each is still the JDK call
     * it was, as the rewrite left it (a step before it). Not in a copy's own code.
     */
    static void byName(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode insn : m.instructions) {
                if (!(insn instanceof MethodInsnNode call)) {
                    continue;
                }
                if (call.getOpcode() == Opcodes.INVOKESTATIC
                        && (call.owner.equals("java/lang/reflect/Proxy") && call.name.equals("newProxyInstance")
                                || call.owner.equals("java/lang/invoke/MethodHandleProxies")
                                        && call.name.equals("asInterfaceInstance"))) {
                    call.owner = Type.getInternalName(LinkageRt.class);
                } else if (call.getOpcode() == Opcodes.INVOKEVIRTUAL
                        && (call.name.equals("loadClass")
                                        && (call.owner.equals("java/lang/ClassLoader")
                                                || call.owner.equals("java/security/SecureClassLoader")
                                                || call.owner.equals("java/net/URLClassLoader"))
                                || call.name.equals("findClass")
                                        && call.owner.equals("java/lang/invoke/MethodHandles$Lookup"))
                        && call.desc.equals("(Ljava/lang/String;)Ljava/lang/Class;")) {
                    call.setOpcode(Opcodes.INVOKESTATIC);
                    call.desc = "(L" + call.owner + ";" + call.desc.substring(1);
                    call.owner = Type.getInternalName(ClassesRt.class);
                    call.itf = false;
                }
            }
        }
    }

    // ---- fields: one hook, carrying the site ----

    // ---- array elements: one hook each, carrying the site ----

    /** What a class's {@code finalize()} is renamed to, so that only the run's own collector ever runs it. */
    static final String FINALIZE = "finalize$determino";

    // ---- calls ----

    /** {@code Thread}'s static methods that {@link #BUILDERS} has the run's own of. */
    static final Set<String> THREAD_BUILDERS = Set.of("ofPlatform", "ofVirtual", "startVirtualThread");

    static final String BUILDERS = "nz/rd/determino/internal/guest/ThreadBuilders";

    /**
     * {@code Thread.ofPlatform()}/{@code ofVirtual()}/{@code startVirtualThread}: {@code
     * nz.rd.determino.internal.guest.ThreadBuilders}' instead, loaded and rewritten inside like the program's own code,
     * whose builders are of the run's own {@code Thread.Builder} (a stand-in: the JDK's is sealed, and its builders make
     * their threads inside the JDK).
     */
    private static boolean threadBuilderCall(MethodInsnNode call) {
        if (call.getOpcode() == Opcodes.INVOKESTATIC
                && call.owner.equals("java/lang/Thread")
                && THREAD_BUILDERS.contains(call.name)) {
            call.owner = BUILDERS;
            return true;
        }
        return false;
    }

    /** {@code Thread}'s methods that code not stepped inside calls as they are: nothing else runs while it does. */
    private static final Set<String> PAUSES = Set.of("yield", "onSpinWait");

    /**
     * The hooks' classes that see to the thread's stores and loads themselves, as what they stand for does: threads and what orders
     * them, the atomics, copies of arrays. Every other hook is outside code, as the call it takes the place of.
     */
    private static final Set<String> ORDER_THEIR_OWN = Set.of(
            Type.getInternalName(AtomicsRt.class),
            Type.getInternalName(HandlesRt.class),
            Type.getInternalName(MemoryRt.class),
            Type.getInternalName(MonitorsRt.class),
            Type.getInternalName(ParkingRt.class),
            Type.getInternalName(ThreadsRt.class));

    /** A call that a hook of the run's takes the place of, as {@link JdkHooks} has it. */
    private boolean hooked(MethodNode m, MethodInsnNode call, String where) {
        JdkHooks.Hook hook = JdkHooks.of(call, ctx);
        if (hook == null) {
            return false;
        }
        if (!ORDER_THEIR_OWN.contains(hook.call().owner)) {
            Crossings.Leaves leaves = crossings.callOut(call);
            if (leaves != Crossings.Leaves.NOTHING) {
                m.instructions.insertBefore(call, leaves.hook());
            }
        }
        if (hook.site()) {
            int site = sites.call(call.owner.replace('/', '.'), call.name, where, ctx.className());
            m.instructions.insertBefore(call, new LdcInsnNode(site));
        }
        if (hook.ofSuper()) {
            m.instructions.insertBefore(call, new LdcInsnNode(Type.getObjectType(call.owner)));
        }
        m.instructions.set(call, hook.call().clone(java.util.Map.of()));
        return true;
    }

    /**
     * A call, by who answers it: the first of these that does. The order counts where two could: a hook's name before all, the
     * run's copies ({@link Surrogates}) before what is asked of the JDK's own classes.
     */
    private void call(ClassNode cn, MethodNode m, MethodInsnNode call, String where) {
        if (Hooks.isHook(call.owner)) {
            return; // A hook an earlier pass put in (threadMade after a new Thread): the sandbox's, never the JDK's.
        }
        if (ctx.isLogging() && logging.starting(m, call)) {
            return;
        }
        HostCalls.throughAddressClass(call);
        host.throughFileSubclass(m, call);
        if (program.commonPoolInside) {
            streams.adoptStream(m, call); // After the call, whoever answers it: Files.list's too.
        } else {
            streams.refuseParallelStream(m, call);
        }
        if (hooked(m, call, where)) {
            return;
        }
        if (commonPool(cn, m, call, where) || heapCall(m, call) || insideCall(m, call)) {
            return;
        }
        String refused = JdkRefusals.of(call, ctx);
        if (refused != null) {
            Hooks.refuse(m, call, refused);
            return;
        }
        if (!ctx.isSurrogate()) {
            loaders.definesClass(m, call);
            loaders.makesLoader(m, call);
            loaders.asksLoader(m, call);
            libraryLoaded(m, call);
            RandomCalls.reflectiveRandoms(m, call);
        }
        if (atomics.internalUnsafe(m, call)
                || atomics.sunUnsafe(m, call)
                || ctx.isSurrogate() && call.name.equals("hashCode") && jdk.elementRead(m, call, where)
                || ctx.asProgram() && jdk.programsHash(m, call, where)
                || copies.hashCall(m, call)
                || (ctx.asProgram() || ctx.isLogging())
                        && (host.fileSystem(m, call)
                                || host.urlCall(m, call)
                                || host.realNetwork(m, call)
                                || host.reflectionCall(m, call))) {
            return;
        }
        if (ctx.isSurrogate()
                && !ctx.atCalls()
                && call.owner.startsWith("java/")
                && call.desc.contains("[")
                && facts.unreachable(call)) {
            // Linked, not called (StringBuilder.append's String.getBytes(byte[], int, byte)): it uses the array all the
            // same.
            Crossings.Leaves leaves = crossings.callOut(call);
            if (leaves != Crossings.Leaves.NOTHING) {
                jdk.arraysGiven(cn, m, call, where);
                m.instructions.insertBefore(call, leaves.hook());
            }
        }
        if (ctx.isSurrogate()
                && !ctx.atCalls()
                && call.name.equals("arraycopy")
                && call.owner.equals("java/lang/System")) {
            m.instructions.set(call, hook(JdkCallsRt.class, "copysArraycopy", call.desc));
            return;
        }
        if (copies.call(m, call)) {
            return;
        }
        if (varHandleCall(cn, m, call, where)
                || seededCall(m, call)
                || socketAddress(cn, m, call)
                || builderGiven(m, call)
                || takesInside(cn, m, call)
                || superOfJdk(m, call)) {
            return;
        }
        boolean virtual = call.getOpcode() == Opcodes.INVOKEVIRTUAL || call.getOpcode() == Opcodes.INVOKEINTERFACE;
        if (virtual && THROWABLE_VIEW.contains(call.name + call.desc) && facts.isThrowable(call.owner)) {
            if (call.desc.equals("()V")) {
                m.instructions.set(call, hook(Rt.class, "printStackTrace", "(Ljava/lang/Throwable;)V"));
                return;
            }
            // The program's view of the stack first (Threads.throwableView); the call itself stands.
            throwableView(call, m);
            return;
        }
        if (call.getOpcode() == Opcodes.INVOKESTATIC
                && call.name.equals("newUpdater")
                && call.owner.startsWith("java/util/concurrent/atomic/")
                && call.owner.endsWith("FieldUpdater")
                && !ctx.isSurrogate()) {
            atomics.newUpdater(m, call);
            return;
        }
        int atomicSite = atomics.atomic(m, call, where);
        if (atomicSite >= 0) {
            accessSites.put(call, atomicSite);
            return;
        }
        plainCall(cn, m, call, where);
    }

    /** Parallel work on arrays and maps: on the run's common pool where it is inside, else refused if they would run in parallel. */
    private boolean commonPool(ClassNode cn, MethodNode m, MethodInsnNode call, String where) {
        if (!program.commonPoolInside) {
            streams.refuseParallelArrays(m, call);
            streams.refuseParallelMap(m, call);
        } else {
            if (call.getOpcode() == Opcodes.INVOKESTATIC
                    && Program.realName(call.owner).equals("java/util/Arrays")
                    && Hooks.has(CommonPoolRt.class, "arrays_" + call.name, call.desc)) {
                // Arrays.parallelSort, parallelPrefix and parallelSetAll: on the run's common pool
                // (CommonPoolRt.arrays_*).
                // They are outside code to the thread that calls them, as the JDK's own are.
                Crossings.Leaves leaves = crossings.callOut(call);
                if (leaves != Crossings.Leaves.NOTHING) {
                    if (!ctx.isSurrogate()) {
                        jdk.arraysGiven(cn, m, call, where);
                    }
                    m.instructions.insertBefore(call, leaves.hook());
                }
                m.instructions.set(call, hook(CommonPoolRt.class, "arrays_" + call.name, call.desc));
                return true;
            }
        }
        return false;
    }

    /** Before a native library is loaded: one that isn't there is missing, as on any JVM. The call itself stays. */
    private void libraryLoaded(MethodNode m, MethodInsnNode call) {
        if ((call.owner.equals("java/lang/System") || call.owner.equals("java/lang/Runtime"))
                && call.desc.equals("(Ljava/lang/String;)V")
                && (call.name.equals("load") || call.name.equals("loadLibrary"))) {
            InsnList check = new InsnList();
            check.add(new InsnNode(Opcodes.DUP));
            check.add(hook(
                    ProcessRt.class, call.name.equals("load") ? "libraryFile" : "library", "(Ljava/lang/String;)V"));
            m.instructions.insertBefore(call, check);
            m.maxStack++;
        }
    }

    /** The heap and what is collected: the run's collector, finalizers and cleaner, never the host's. */
    private boolean heapCall(MethodNode m, MethodInsnNode call) {
        if (call.getOpcode() == Opcodes.INVOKESTATIC
                && call.owner.equals("java/lang/System")
                && call.name.equals("gc")
                && call.desc.equals("()V")) {
            m.instructions.set(
                    call,
                    new MethodInsnNode(
                            Opcodes.INVOKESTATIC,
                            Hooks.GC,
                            "collect",
                            "()V",
                            false)); // The run's collector, not the host's.
            return true;
        }
        if (call.owner.equals("java/lang/Runtime")
                && call.desc.equals("()J")
                && (call.name.equals("freeMemory")
                        || call.name.equals("totalMemory")
                        || call.name.equals("maxMemory"))) {
            // The run's, never the host's.
            InsnList heap = new InsnList();
            heap.add(new LdcInsnNode(call.name.equals("freeMemory") ? 0 : call.name.equals("totalMemory") ? 1 : 2));
            heap.add(hook(HeapRt.class, "gcMemory", "(Ljava/lang/Runtime;I)J"));
            m.instructions.insert(call, heap);
            m.instructions.remove(call);
            return true;
        }
        if (call.getOpcode() != Opcodes.INVOKESTATIC
                && call.name.equals("finalize")
                && call.desc.equals("()V")
                && facts.finalizesItself(call.owner)) {
            call.name = FINALIZE; // super.finalize(), and the odd call by hand: the program's own, renamed.
            return true;
        }
        if (call.getOpcode() == Opcodes.INVOKESTATIC
                && call.owner.equals("java/lang/System")
                && call.name.equals("runFinalization")
                && call.desc.equals("()V")) {
            m.instructions.set(
                    call, new MethodInsnNode(Opcodes.INVOKESTATIC, Hooks.GC, "runFinalization", "()V", false));
            return true;
        }
        if (call.getOpcode() == Opcodes.INVOKESTATIC
                && call.owner.equals("jdk/internal/ref/CleanerFactory")
                && call.name.equals("cleaner")) {
            // The JDK's shared cleaner, for its own classes inside (Timer): the run's.
            m.instructions.set(
                    call,
                    new MethodInsnNode(
                            Opcodes.INVOKESTATIC,
                            Program.SURROGATE + "java/lang/ref/Cleaner",
                            "common",
                            "()L" + Program.SURROGATE + "java/lang/ref/Cleaner;",
                            false));
            return true;
        }
        return false;
    }

    /** A call that code of determino's own, itself inside, answers: a logger, a system resource, a thread builder, {@code Guest}. */
    private boolean insideCall(MethodNode m, MethodInsnNode call) {
        if (call.getOpcode() == Opcodes.INVOKESTATIC
                && call.owner.equals("java/lang/System")
                && call.name.equals("getLogger")) {
            // A System.Logger over the process's own java.util.logging, as the JDK's finder gives one over the JVM's.
            m.instructions.set(
                    call,
                    new MethodInsnNode(
                            Opcodes.INVOKESTATIC,
                            LoggingCopy.LOGGING + "DeterminoLogging",
                            "systemLogger",
                            call.desc,
                            false));
            return true;
        }
        if (call.getOpcode() == Opcodes.INVOKESTATIC
                && call.owner.equals("java/lang/ClassLoader")
                && call.name.startsWith("getSystemResource")) {
            // getSystemResource, getSystemResources, getSystemResourceAsStream: that loader's getResource...
            m.instructions.insertBefore(call, hook(ClassesRt.class, "systemClassLoader", "()Ljava/lang/ClassLoader;"));
            m.instructions.insertBefore(call, new InsnNode(Opcodes.SWAP));
            call.setOpcode(Opcodes.INVOKEVIRTUAL);
            call.name = "get" + call.name.substring("getSystem".length());
            return true;
        }
        if (ctx.isSurrogate()
                && call.owner.equals("java/util/ResourceBundle")
                && call.name.equals("getBundle")
                && call.desc.equals("(Ljava/lang/String;)Ljava/util/ResourceBundle;")) {
            // A JDK class's own, which only its module sees, and the copy isn't in it.
            m.instructions.insertBefore(call, new LdcInsnNode(Program.realName(ctx.className())));
            m.instructions.set(
                    call,
                    hook(Jul.class, "ownBundle", "(Ljava/lang/String;Ljava/lang/String;)Ljava/util/ResourceBundle;"));
            return true;
        }
        if (threadBuilderCall(call)) {
            // In the JDK's code inside too: Executors.newVirtualThreadPerTaskExecutor makes its factory with
            // Thread.ofVirtual().
            return true;
        }
        if (call.owner.equals("nz/rd/determino/Guest") && call.getOpcode() == Opcodes.INVOKESTATIC) {
            call.owner = "nz/rd/determino/internal/sandbox/GuestRt"; // Guest's calls go to the run's side of them.
            return true;
        }
        return false;
    }

    /** The accesses through a VarHandle and those of the JDK's atomics in the method being rewritten, as they were, and each one's site. */
    private final Map<AbstractInsnNode, Integer> accessSites = new IdentityHashMap<>();

    /** A VarHandle's fence, or an access through one. */
    private boolean varHandleCall(ClassNode cn, MethodNode m, MethodInsnNode call, String where) {
        if (call.getOpcode() == Opcodes.INVOKESTATIC
                && call.owner.equals("java/lang/invoke/VarHandle")
                && call.name.endsWith("Fence")
                && call.desc.equals("()V")) {
            InsnList code = new InsnList();
            code.add(new LdcInsnNode(call.name));
            code.add(hook(AtomicsRt.class, "varHandleFence", "(Ljava/lang/String;)V"));
            m.instructions.insert(call, code);
            m.instructions.remove(call);
            return true;
        }
        if (call.getOpcode() == Opcodes.INVOKEVIRTUAL
                && call.owner.equals("java/lang/invoke/VarHandle")
                && AtomicCalls.VAR_HANDLE_MODES.contains(call.name)) {
            accessSites.put(call, atomics.varHandle(cn, m, call, where));
            return true;
        }
        return false;
    }

    /** A generator, or a thread left to the JDK to name: made with what the run gives it. */
    private boolean seededCall(MethodNode m, MethodInsnNode call) {
        if (call.getOpcode() == Opcodes.INVOKESPECIAL && call.name.equals("<init>") && seededConstructor(m, call)) {
            return true;
        }
        if (call.getOpcode() == Opcodes.INVOKESTATIC
                && call.owner.equals("java/security/SecureRandom")
                && (call.name.equals("getInstance") || call.name.equals("getInstanceStrong"))) {
            // Whatever algorithm or provider is asked for: the run's deterministic one. Arguments dropped.
            Type[] args = Type.getArgumentTypes(call.desc);
            InsnList code = new InsnList();
            for (int i = args.length - 1; i >= 0; i--) {
                code.add(new InsnNode(args[i].getSize() == 2 ? Opcodes.POP2 : Opcodes.POP));
            }
            code.add(hook(SeedsRt.class, "secureRandom", "()Ljava/security/SecureRandom;"));
            m.instructions.insert(call, code);
            m.instructions.remove(call);
            return true;
        }
        return false;
    }

    /** {@code new InetSocketAddress(host, port)}, which would ask the host's resolver: the run's is asked. */
    private boolean socketAddress(ClassNode cn, MethodNode m, MethodInsnNode call) {
        if (call.getOpcode() == Opcodes.INVOKESPECIAL
                && call.owner.equals("java/net/InetSocketAddress")
                && (call.name + call.desc).equals("<init>(Ljava/lang/String;I)V")
                && facts.isA(cn.name, "java/net/InetSocketAddress")
                && m.name.equals("<init>")
                && superCall(m, call)) {
            // A subclass's super(host, port): with the address the run's resolver gives.
            InsnList before = new InsnList();
            before.add(new InsnNode(Opcodes.SWAP));
            before.add(hook(SocketsRt.class, "superAddress", "(Ljava/lang/String;)Ljava/net/InetAddress;"));
            before.add(new InsnNode(Opcodes.SWAP));
            m.instructions.insertBefore(call, before);
            call.desc = "(Ljava/net/InetAddress;I)V";
            return true;
        }
        if (call.getOpcode() == Opcodes.INVOKESPECIAL
                && call.owner.equals("java/net/InetSocketAddress")
                && (call.name + call.desc).equals("<init>(Ljava/lang/String;I)V")) {
            // Its constructor asks the host's resolver: the run makes the socket address instead
            // (SocketsRt.socketAddress), resolved, or left unresolved for a name the run's resolver refuses. The
            // object the program made stays where it is, under the two: the NEW and its DUP stay too (frames in the
            // method name the NEW for what is on the stack there), and are dropped after the call.
            call.setOpcode(Opcodes.INVOKESTATIC);
            call.owner = "nz/rd/determino/internal/sandbox/SocketsRt";
            call.name = "socketAddress";
            call.desc = "(Ljava/lang/String;I)Ljava/net/InetSocketAddress;";
            call.itf = false;
            InsnList after = new InsnList();
            after.add(new InsnNode(Opcodes.SWAP));
            after.add(new InsnNode(Opcodes.POP));
            after.add(new InsnNode(Opcodes.SWAP));
            after.add(new InsnNode(Opcodes.POP));
            m.instructions.insert(call, after);
            return true;
        }
        return false;
    }

    /** A string builder inside given to a method of the JDK's that takes only its own: its characters are. */
    private boolean builderGiven(MethodNode m, MethodInsnNode call) {
        if (ctx.className().equals(Program.SURROGATE + "java/lang/AbstractStringBuilder")
                && m.desc.startsWith("(Ljava/lang/StringBuffer;)")
                && call.owner.equals(ctx.className())
                && call.desc.startsWith("(L" + ctx.className() + ";)")) {
            // append(StringBuffer) appends it as an AbstractStringBuilder: the JDK's StringBuffer, left outside, isn't
            // the copy's, so it is appended as the CharSequence it is (through its own synchronized charAt).
            call.desc =
                    "(Ljava/lang/CharSequence;)" + Type.getReturnType(call.desc).getDescriptor();
            return true;
        }
        if (call.owner.equals("java/lang/String")
                && call.name.equals("<init>")
                && (call.desc.equals("(L" + Program.SURROGATE + "java/lang/StringBuilder;)V")
                        || call.desc.equals(
                                "(L" + Program.SURROGATE + "java/lang/AbstractStringBuilder;Ljava/lang/Void;)V"))) {
            // A builder inside (java.lang.StringBuilder UNDER_TEST) made into a String (its toString, new String(sb)):
            // String can't take the sandbox's, so its characters are copied out first, through its own code
            // (getChars), into String(char[]).
            InsnList code = new InsnList();
            if (call.desc.endsWith("Void;)V")) {
                code.add(new InsnNode(Opcodes.POP));
            }
            String asb = Type.getArgumentTypes(call.desc)[0].getInternalName(); // Public StringBuilder where it can be.
            int sb = m.maxLocals;
            int chars = sb + 1;
            m.maxLocals += 2;
            code.add(new VarInsnNode(Opcodes.ASTORE, sb));
            code.add(new VarInsnNode(Opcodes.ALOAD, sb));
            code.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, asb, "length", "()I", false));
            code.add(new IntInsnNode(Opcodes.NEWARRAY, Opcodes.T_CHAR));
            code.add(new VarInsnNode(Opcodes.ASTORE, chars));
            code.add(new VarInsnNode(Opcodes.ALOAD, sb));
            code.add(new InsnNode(Opcodes.ICONST_0));
            code.add(new VarInsnNode(Opcodes.ALOAD, chars));
            code.add(new InsnNode(Opcodes.ARRAYLENGTH));
            code.add(new VarInsnNode(Opcodes.ALOAD, chars));
            code.add(new InsnNode(Opcodes.ICONST_0));
            code.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, asb, "getChars", "(II[CI)V", false));
            code.add(new VarInsnNode(Opcodes.ALOAD, chars));
            m.instructions.insertBefore(call, code);
            call.desc = "([C)V";
            return true;
        }
        return false;
    }

    /**
     * Whether a class may have calls it links itself: from Java 7's class files on. One of Java 6's (Netty's) is made one of
     * Java 7's, if it has the stack maps that the verifier wants from then on.
     */
    private static boolean mayLinkCalls(ClassNode cn) {
        int version = cn.version & 0xffff;
        if (version >= Opcodes.V1_7) {
            return true;
        }
        if (version < Opcodes.V1_6) {
            return false;
        }
        for (MethodNode m : cn.methods) {
            boolean branches = !m.tryCatchBlocks.isEmpty();
            boolean maps = false;
            for (AbstractInsnNode insn : m.instructions) {
                if (insn.getOpcode() == Opcodes.JSR || insn.getOpcode() == Opcodes.RET) {
                    return false;
                }
                branches |= insn instanceof JumpInsnNode
                        || insn instanceof TableSwitchInsnNode
                        || insn instanceof LookupSwitchInsnNode;
                maps |= insn instanceof FrameNode;
            }
            if (branches && !maps) {
                return false;
            }
        }
        cn.version = Opcodes.V1_7;
        return true;
    }

    /** A method of the JDK's that takes or returns a class now inside: refused by name, or linked at the call. */
    private boolean takesInside(ClassNode cn, MethodNode m, MethodInsnNode call) {
        if (!call.owner.startsWith(Program.SURROGATE)
                && !call.owner.startsWith("[")
                && (!isGuest(call.owner) // Or one of the program's that extends the JDK's, and says nothing of it.
                        || call.getOpcode() == Opcodes.INVOKEINTERFACE
                                && facts.inheritedFromOutside(call.owner, call.name + call.desc))
                && !call.owner.equals("java/lang/invoke/VarHandle")
                // A handle's invoke is linked by the call's own types: a handle on a method outside takes the run's
                // (SeamsRt.runHandle).
                && !(call.owner.equals("java/lang/invoke/MethodHandle")
                        && (call.name.equals("invoke") || call.name.equals("invokeExact")))
                && call.desc.contains(Program.SURROGATE)) {
            // A JDK method that takes or returns a class now inside: it would get the sandbox's, not its own. The run
            // ends here, by name; the call goes (its descriptor no longer matches what is on the stack). Unless the
            // object it is called on is the program's, whose class has the method with the sandbox's: known at the
            // call.
            String what = "The JDK's " + call.owner.replace('/', '.') + "." + call.name
                    + ", which takes or returns "
                    + call.desc.replace(Program.SURROGATE, "").replace('/', '.') + " (a class the sandbox has inside),"
                    + " can't be given the sandbox's own";
            if ((call.getOpcode() == Opcodes.INVOKEINTERFACE || call.getOpcode() == Opcodes.INVOKEVIRTUAL)
                    && mayLinkCalls(cn)) {
                m.instructions.set(
                        call,
                        new InvokeDynamicInsnNode(
                                call.name, "(L" + call.owner + ";" + call.desc.substring(1), OwnMethods.LINK, what));
                return true;
            }
            InsnList code = new InsnList();
            code.add(new LdcInsnNode(what));
            code.add(hook(Rt.class, "unsupported", "(Ljava/lang/String;)V"));
            Type[] args = Type.getArgumentTypes(call.desc);
            for (int i = args.length - 1; i >= 0; i--) {
                code.add(new InsnNode(args[i].getSize() == 2 ? Opcodes.POP2 : Opcodes.POP));
            }
            if (call.getOpcode() != Opcodes.INVOKESTATIC) {
                code.add(new InsnNode(Opcodes.POP));
            }
            Type ret = Type.getReturnType(call.desc);
            switch (ret.getSort()) {
                case Type.VOID -> {}
                case Type.LONG -> code.add(new InsnNode(Opcodes.LCONST_0));
                case Type.DOUBLE -> code.add(new InsnNode(Opcodes.DCONST_0));
                case Type.FLOAT -> code.add(new InsnNode(Opcodes.FCONST_0));
                case Type.OBJECT, Type.ARRAY -> code.add(new InsnNode(Opcodes.ACONST_NULL));
                default -> code.add(new InsnNode(Opcodes.ICONST_0));
            }
            m.instructions.insert(call, code);
            m.instructions.remove(call);
            return true;
        }
        return false;
    }

    /** {@code super.hashCode()} and {@code super.uncaughtException(..)}, where they reach the JDK's own. */
    private boolean superOfJdk(MethodNode m, MethodInsnNode call) {
        String sig = call.name + call.desc;
        if (call.getOpcode() == Opcodes.INVOKESPECIAL
                && sig.equals("hashCode()I")
                && (call.owner.equals("java/lang/Object")
                        || !isGuest(call.owner)
                                && !call.owner.startsWith(Program.SURROGATE)
                                && ClassFacts.objectsHashCode(call.owner))) {
            // super.hashCode() of Object's, named on Object (javac) or on a JDK superclass: the identity hash.
            m.instructions.set(call, hook(SeedsRt.class, "identityHashCode", "(Ljava/lang/Object;)I"));
            return true;
        }
        if (call.getOpcode() == Opcodes.INVOKESPECIAL
                && call.owner.equals("java/lang/ThreadGroup")
                && sig.equals("uncaughtException(Ljava/lang/Thread;Ljava/lang/Throwable;)V")) {
            // super.uncaughtException in the program's group: up to the run's default handler, not the host's.
            m.instructions.set(
                    call,
                    hook(
                            ThreadsRt.class,
                            "threadGroupUncaught",
                            "(Ljava/lang/ThreadGroup;Ljava/lang/Thread;Ljava/lang/Throwable;)V"));
            return true;
        }
        return false;
    }

    /** A call made as it is written: what goes before it and after it, and the run's end if it would block unseen. */
    private void plainCall(ClassNode cn, MethodNode m, MethodInsnNode call, String where) {
        // Statics that only ask or call back: harmless outside. ForkJoinPool.managedBlock, on a thread that isn't one
        // of its workers, only calls the blocker's own methods on the calling thread (the surrogate locks' conditions
        // block through it).
        boolean harmless = call.getOpcode() == Opcodes.INVOKESTATIC && JdkCalls.HARMLESS_STATICS.contains(call.name);
        // Only the program's own calls: a surrogate reaching a class left outside (CompletableFuture's tasks are
        // ForkJoinTasks) is a partial surrogate list, and running one there is caught as escaped or stalled.
        String outside = harmless || !ctx.asProgram() ? null : jdk.blockingOutside(call.owner);
        if (outside != null) {
            // It would block, or start threads, where the sandbox can't see: the run ends here, saying how to bring it
            // in.
            InsnList before = new InsnList();
            before.add(new LdcInsnNode(call.owner.replace('/', '.') + "." + call.name
                    + " runs as the JDK's own code, outside the sandbox, where it blocks"
                    + " or starts threads unseen. Bring it inside with treat(Treatment."
                    + nz.rd.determino.Treatment.UNDER_TEST + ", \"" + outside
                    + "\")"));
            before.add(hook(Rt.class, "unsupported", "(Ljava/lang/String;)V"));
            m.instructions.insertBefore(call, before);
        } else {
            // A stand-in (a replaced channel) runs as written: to the program, it is the JDK's code.
            boolean standIn = call.owner.startsWith(Program.SURROGATE)
                    && Program.replaced(call.owner.substring(Program.SURROGATE.length()));
            if (isGuest(call.owner) && !standIn && !ctx.atCalls() && inlining.notInlined(cn, m, call)) {
                // A call C2 makes rather than inlines: what is before it stays before it, and what the loop reads after
                // it is
                // read again (the run decides, with the compiler layer or hoisting on).
                m.instructions.insertBefore(call, hook(JdkCallsRt.class, "compiledCall", "()V"));
                m.instructions.insert(call, hook(JdkCallsRt.class, "compiledCall", "()V"));
            }
            Crossings.Leaves leaves = crossings.callOut(call);
            if (leaves != Crossings.Leaves.NOTHING) {
                if (!ctx.isSurrogate() || !ctx.atCalls()) {
                    jdk.arraysGiven(cn, m, call, where);
                }
                m.instructions.insertBefore(call, leaves.hook());
            }
            if (!ctx.isSurrogate()
                    && !ctx.atCalls()
                    && !program.view(call.owner).steppedInside()) {
                jdk.sharedGiven(m, call, Program.realName(call.owner), call.name, call.desc, where);
            }
            if (!ctx.isSurrogate() && !ctx.atCalls()) {
                // Code not stepped inside makes its calls as they are: the call into it was the step.
                if (sharedOutside.contains(call)) {
                    jdk.outsideUse(m, call, where);
                }
                jdk.classValue(m, call);
                jdk.threadSetting(m, call);
                jdk.unsteppedCall(cn, m, call, where);
                jdk.arraysGivenInItsStep(cn, m, call, where);
            } else if (ctx.isSurrogate() && program.view(ctx.className()).steppedInside()) {
                jdk.elementRead(m, call, where); // Its hash was asked of before (specialCase's hashCall).
                jdk.copysCall(cn, m, call, where);
            } else if (ctx.atCalls() && jdk.libraryMayRunTheProgram(call)) {
                jdk.libraryRan(m, call, where);
            }
            if (leaves != Crossings.Leaves.NOTHING && !ctx.atCalls() && m.instructions.contains(call)) {
                jdk.buffersGiven(m, call);
            }
        }
    }

    /**
     * Before the program gets a throwable's stack or prints it ({@code getStackTrace}, {@code printStackTrace}): the
     * throwable, again, to {@link Rt#throwableStack}, which puts the program's view of the stack where the JDK's
     * methods read it. The call itself stands.
     */
    private void throwableView(MethodInsnNode call, MethodNode m) {
        boolean prints = call.name.equals("printStackTrace");
        InsnList before = new InsnList();
        if (!call.desc.startsWith("()")) {
            // printStackTrace(PrintStream) or (PrintWriter): its argument is on the stack over the throwable.
            before.add(new InsnNode(Opcodes.SWAP));
        }
        before.add(new InsnNode(Opcodes.DUP));
        before.add(new InsnNode(prints ? Opcodes.ICONST_1 : Opcodes.ICONST_0));
        before.add(hook(Rt.class, "throwableStack", "(Ljava/lang/Throwable;Z)V"));
        if (!call.desc.startsWith("()")) {
            before.add(new InsnNode(Opcodes.SWAP));
        }
        m.instructions.insertBefore(call, before);
    }

    /** Throwable's methods that show its stack. */
    private static final Set<String> THROWABLE_VIEW = Set.of(
            "getStackTrace()[Ljava/lang/StackTraceElement;",
            "printStackTrace()V",
            "printStackTrace(Ljava/io/PrintStream;)V",
            "printStackTrace(Ljava/io/PrintWriter;)V");

    // ---- code around a whole method (a synchronized method's monitor, a static initialiser's bracket) ----

    private static final byte[][] SECURITY_PREFIXES = {
        "java/security/".getBytes(StandardCharsets.US_ASCII),
        "javax/crypto/".getBytes(StandardCharsets.US_ASCII),
        "javax/net/ssl/".getBytes(StandardCharsets.US_ASCII),
        "java/net/URLClassLoader".getBytes(StandardCharsets.US_ASCII) // Its classes are rewritten as it defines them.
    };

    /** Whether a class file names a class in java.security, javax.crypto or javax.net.ssl, or URLClassLoader. */
    static boolean usesSecurityApis(byte[] classFile) {
        // One pass: each prefix starts "java", so only where that is does any prefix need checking.
        for (int i = 0; i + 4 <= classFile.length; i++) {
            if (classFile[i] == 'j' && classFile[i + 1] == 'a' && classFile[i + 2] == 'v' && classFile[i + 3] == 'a') {
                for (byte[] p : SECURITY_PREFIXES) {
                    if (Arrays.equals(classFile, i, Math.min(i + p.length, classFile.length), p, 0, p.length)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}

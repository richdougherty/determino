package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Hooks.hook;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * What a call from the program into the JDK's own code, left unseen, is to the run: a step that may switch threads
 * and fence ({@link ClassView#callSynchronises}), a read or view of the program's arrays, or a call that would block
 * outside. The
 * driver's last word on a call that nothing more specific took.
 */
final class JdkCalls {
    /** Object's methods that a class may only call on itself: not through a helper, which takes any Object. */
    private static final Set<String> PROTECTED_OF_OBJECT = Set.of("clone", "finalize");

    /** The prefix of the name of a helper that makes a call into the JDK's code judged by its receiver. */
    static final String HELPER = "$determino$jdk$";

    private final RewriteContext ctx;
    private final Program program;
    private final Sites sites;
    private final ClassFacts facts;

    JdkCalls(RewriteContext ctx) {
        this.ctx = ctx;
        this.program = ctx.program;
        this.sites = ctx.sites;
        this.facts = ctx.facts;
    }

    /**
     * The classes of java.util.concurrent that block or start threads: left outside, they would do so for real,
     * holding the run's only running thread. (The non-blocking ones, such as {@code ConcurrentHashMap}, may stay
     * outside: a call is one step that may touch anything.)
     */
    private static final Set<String> BLOCKING = Set.of(
            "CountDownLatch",
            "CyclicBarrier",
            "Semaphore",
            "Phaser",
            "Exchanger",
            "FutureTask",
            "CompletableFuture",
            "ForkJoinPool",
            "ForkJoinTask",
            "RecursiveTask",
            "RecursiveAction",
            "CountedCompleter",
            "ThreadPoolExecutor",
            "ScheduledThreadPoolExecutor",
            "Executors",
            "ExecutorCompletionService",
            "AbstractExecutorService",
            "SynchronousQueue",
            "LinkedTransferQueue",
            "DelayQueue",
            "ArrayBlockingQueue",
            "LinkedBlockingQueue",
            "LinkedBlockingDeque",
            "PriorityBlockingQueue",
            "StructuredTaskScope",
            "ThreadPerTaskExecutor",
            // Its default executor is the common pool, its submit blocks on a full buffer.
            "SubmissionPublisher");

    static final Set<String> HARMLESS_STATICS = Set.of(
            "managedBlock",
            "getCommonPoolParallelism",
            "commonPool",
            "getBlocker",
            "inForkJoinPool",
            "getSurplusQueuedTaskCount",
            "getPool");

    /**
     * The classes whose call starts threads or runs tasks on the JDK's own pools: brought inside alone, the copy
     * calls a pool, an executor or a synchroniser left outside, which starts threads the run doesn't know, or blocks
     * where it can't see ({@code ThreadPoolExecutor.submit}'s {@code FutureTask}). For these
     * the run's advice names the package, which is enough; for the rest, the class itself is.
     */
    static final Set<String> NEEDS_PACKAGE = Set.of(
            "Executors",
            "CompletableFuture",
            "StructuredTaskScope",
            "ThreadPerTaskExecutor",
            "SubmissionPublisher",
            "ExecutorCompletionService",
            "AbstractExecutorService",
            "ThreadPoolExecutor",
            "ScheduledThreadPoolExecutor",
            "ForkJoinPool",
            "ForkJoinTask",
            "RecursiveTask",
            "RecursiveAction",
            "CountedCompleter");

    /** The binary name of a class that would block outside the sandbox, if {@code owner} is one left outside; else null. */
    String blockingOutside(String owner) {
        if (program.hasSurrogate(owner) || owner.startsWith(Program.SURROGATE)) {
            return null;
        }
        int dollar = owner.indexOf('$');
        String outer = dollar < 0 ? owner : owner.substring(0, dollar);
        boolean blocking = outer.startsWith("java/util/concurrent/locks/")
                        && !outer.endsWith("/Lock")
                        && !outer.endsWith("/ReadWriteLock")
                        && !outer.endsWith("/Condition")
                || outer.startsWith("java/util/concurrent/")
                        && outer.indexOf('/', "java/util/concurrent/".length()) < 0
                        && BLOCKING.contains(outer.substring("java/util/concurrent/".length()));
        if (!blocking) {
            return null;
        }
        int slash = outer.lastIndexOf('/');
        return NEEDS_PACKAGE.contains(outer.substring(slash + 1)) ? "java.util.concurrent.**" : outer.replace('/', '.');
    }

    /** Classes whose methods only read an array they are given, but for those {@link #writesArray} names. */
    private static final Set<String> READ_ARRAYS = Set.of(
            "java/lang/String",
            "java/lang/StringBuilder",
            "java/lang/StringBuffer",
            "java/util/Arrays",
            "java/util/Objects",
            "java/util/List",
            "java/util/Set",
            "java/util/stream/Stream",
            "java/util/stream/IntStream",
            "java/util/stream/LongStream",
            "java/util/stream/DoubleStream");

    /** Whether a call may write an array it is given: one not known to only read it may. */
    static boolean writesArray(MethodInsnNode call) {
        return switch (call.name) {
            case "clone", "<init>" -> false;
            case "fill", "sort", "setAll", "toArray", "getChars", "getBytes" -> true;
            default -> call.name.startsWith("parallel") || !READ_ARRAYS.contains(Program.realName(call.owner));
        };
    }

    /**
     * {@code super.clone()}, or {@code clone()} in a class that inherits Object's: it reads every field of the object where
     * nobody sees.
     */
    private static boolean copiesFields(MethodInsnNode call) {
        return call.owner.equals("java/lang/Object") && call.name.equals("clone");
    }

    private static final String HOOKS = Program.class.getPackageName().replace('.', '/') + "/";

    /** An element's store, already rewritten. */
    private static boolean storesElement(AbstractInsnNode insn) {
        return insn instanceof MethodInsnNode c
                && c.owner.equals(Type.getInternalName(MemoryRt.class))
                && c.name.startsWith("astore");
    }

    /**
     * Whether {@code insn}, before a call whose last argument is an array, was put there by the rewriter and made no
     * array: a hook that returns nothing, one that takes the array to the host's code ({@link SeamsRt}: a copy, still nobody
     * else's), or a constant given to one.
     */
    private static boolean hooked(AbstractInsnNode insn) {
        return insn.getOpcode() == Opcodes.LDC
                || insn instanceof MethodInsnNode c
                        && c.owner.startsWith(HOOKS)
                        && !storesElement(c)
                        && (c.desc.endsWith(")V") || c.owner.equals(Type.getInternalName(SeamsRt.class)));
    }

    /**
     * A call that hands an array to code not stepped inside ({@code Arrays.fill}, {@code sort}, {@code toArray},
     * {@code getChars}, {@code new String(char[])}), or an array's {@code clone}: that code reads and writes the
     * array's elements where nobody sees, so the call is a step that names them. Without it two threads that share the
     * array would seem to have nothing in common, and a search would leave out the runs where they meet the other way
     * round. In a copy's code a call that only reads one ({@code ArrayList.grow}'s {@code Arrays.copyOf}) is no step of its
     * own, but part of the one before. Not for an array made in the call's own arguments (a call with varargs): no other thread has it. Nor for a
     * call that is a step on anything already.
     */
    void arraysGiven(ClassNode cn, MethodNode m, MethodInsnNode call, String where) {
        if (!synchronisesAnyway(call)) { // Else the call is a step that may touch anything (unsteppedCall).
            boolean step = !ctx.isSurrogate() || writesArray(call);
            arraysGiven(cn, m, call, where, step ? "jdkGivenArrays" : "copyReadsArrays");
        }
    }

    private boolean synchronisesAnyway(MethodInsnNode call) {
        ClassView callee = program.view(call.owner);
        return !call.name.equals("<init>") // A constructor is no step of its own.
                && callee.callSynchronises() && !callee.ownCopy() && facts.finalJdkClass(call.owner);
    }

    /**
     * As {@link #arraysGiven}, for a call that is a step on anything already ({@code StringBuffer.append(char[])}, {@code
     * Formatter.format}): what it reads of the arrays is told as part of that step, so it goes nearer the call. A helper
     * made for the call ({@link #unsteppedCall}) does so itself.
     */
    void arraysGivenInItsStep(ClassNode cn, MethodNode m, MethodInsnNode call, String where) {
        if (m.instructions.contains(call) && synchronisesAnyway(call)) {
            arraysGiven(cn, m, call, where, "copyReadsArrays");
        }
    }

    /**
     * Before a call that is given buffers over the program's arrays ({@code buffer.put(src)}), and after any step of its own: the
     * JDK's code reads them.
     */
    void buffersGiven(MethodNode m, MethodInsnNode call) {
        Type[] args = Type.getArgumentTypes(call.desc);
        int first = 0;
        while (first < args.length && !isBuffer(args[first])) {
            first++;
        }
        if (first == args.length) {
            return;
        }
        InsnList before = new InsnList();
        Operands held = Operands.take(m, args, first, before);
        for (int i = first; i < args.length; i++) {
            if (isBuffer(args[i])) {
                before.add(held.load(i));
                before.add(hook(JdkCallsRt.class, "callReadsBuffer", "(Ljava/nio/Buffer;)V"));
            }
        }
        held.back(before);
        m.instructions.insertBefore(call, before);
    }

    private static boolean isBuffer(Type t) {
        return t.getSort() == Type.OBJECT
                && t.getInternalName().startsWith("java/nio/")
                && t.getInternalName().endsWith("Buffer");
    }

    private void arraysGiven(ClassNode cn, MethodNode m, MethodInsnNode call, String where, String hook) {
        if ((cn.access & Opcodes.ACC_ENUM) != 0 && m.name.equals("values") && m.desc.startsWith("()")) {
            return; // An enum's values(), as javac writes it, copies an array that nothing changes.
        }
        if (copiesFields(call)) {
            InsnList before = new InsnList();
            before.add(new InsnNode(Opcodes.DUP));
            before.add(new LdcInsnNode(sites.call("java.lang.Object", call.name, where, ctx.className())));
            before.add(hook(JdkCallsRt.class, "copiesFields", "(Ljava/lang/Object;I)V"));
            m.instructions.insertBefore(call, before);
            return;
        }
        Type[] args = Type.getArgumentTypes(call.desc);
        boolean receiver = call.owner.startsWith("[") && call.name.equals("clone");
        List<Integer> arrays = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].getSort() == Type.ARRAY) {
                arrays.add(i);
            }
        }
        AbstractInsnNode last = call.getPrevious();
        while (last != null && (last.getOpcode() < 0 || last.getOpcode() == Opcodes.CHECKCAST || hooked(last))) {
            last = last.getPrevious();
        }
        if (last != null
                && !arrays.isEmpty()
                && arrays.get(arrays.size() - 1) == args.length - 1
                && (last.getOpcode() >= Opcodes.IASTORE && last.getOpcode() <= Opcodes.SASTORE
                        || storesElement(last)
                        || last.getOpcode() == Opcodes.ANEWARRAY
                        || last.getOpcode() == Opcodes.NEWARRAY)) {
            arrays.remove(arrays.size() - 1); // Just made, and filled as javac fills one.
        }
        if (!receiver && arrays.isEmpty()) {
            return;
        }
        InsnList before = new InsnList();
        Operands held = null;
        if (receiver) {
            before.add(new InsnNode(Opcodes.DUP));
            before.add(new InsnNode(Opcodes.ACONST_NULL));
        } else {
            held = Operands.take(m, args, arrays.get(0), before);
            before.add(held.load(arrays.get(0)));
            before.add(
                    arrays.size() > 1
                            ? held.load(arrays.get(1))
                            : new InsnNode(Opcodes.ACONST_NULL));
        }
        before.add(new InsnNode(writesArray(call) ? Opcodes.ICONST_1 : Opcodes.ICONST_0));
        before.add(new LdcInsnNode(sites.call(
                receiver ? "java.lang.Object" : Program.realName(call.owner).replace('/', '.'),
                call.name.equals("<init>") ? "new" : call.name,
                where,
                ctx.className())));
        before.add(hook(JdkCallsRt.class, hook, "(Ljava/lang/Object;Ljava/lang/Object;ZI)V"));
        if (held != null) {
            held.back(before);
        }
        m.instructions.insertBefore(call, before);
    }

    /**
     * The returns of the class's lambdas that give the JDK an array to fill ({@code stream.toArray(n -> shared)}), each with
     * its method: not {@code String[]::new}'s, whose array no other thread has.
     */
    Map<AbstractInsnNode, MethodNode> arraysGenerated(ClassNode cn) {
        Set<String> generators = new HashSet<>();
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode insn : m.instructions) {
                if (insn instanceof InvokeDynamicInsnNode indy
                        && Program.realName(Type.getReturnType(indy.desc).getInternalName())
                                .equals("java/util/function/IntFunction")
                        && indy.bsmArgs.length > 1
                        && indy.bsmArgs[1] instanceof Handle impl
                        && impl.getOwner().equals(cn.name)
                        && Type.getReturnType(impl.getDesc()).getSort() == Type.ARRAY) {
                    generators.add(impl.getName() + impl.getDesc());
                }
            }
        }
        Map<AbstractInsnNode, MethodNode> returns = new LinkedHashMap<>();
        for (MethodNode m : cn.methods) {
            if (generators.contains(m.name + m.desc)) {
                for (AbstractInsnNode insn : m.instructions) {
                    if (insn.getOpcode() == Opcodes.ARETURN
                            && insn.getPrevious().getOpcode() != Opcodes.ANEWARRAY) {
                        returns.put(insn, m);
                    }
                }
            }
        }
        return returns;
    }

    /** Before one of {@link #arraysGenerated}: a step on the elements that the JDK is about to write, unseen. */
    void generatedGiven(MethodNode m, AbstractInsnNode returns) {
        String simple = ctx.className().substring(ctx.className().lastIndexOf('/') + 1);
        int line = 0;
        for (AbstractInsnNode i = returns; i != null && line == 0; i = i.getPrevious()) {
            line = i instanceof LineNumberNode l ? l.line : 0;
        }
        InsnList before = new InsnList();
        before.add(new InsnNode(Opcodes.DUP));
        before.add(new InsnNode(Opcodes.ACONST_NULL));
        before.add(new InsnNode(Opcodes.ICONST_1));
        before.add(new LdcInsnNode(sites.call(
                "java.util.function.IntFunction", "apply", simple + "." + m.name + ":" + line, ctx.className())));
        before.add(hook(JdkCallsRt.class, "jdkGivenArrays", "(Ljava/lang/Object;Ljava/lang/Object;ZI)V"));
        m.instructions.insertBefore(returns, before);
    }

    /** Whether an object of a declared type (internal name) may be one that threads share, of the JDK's own code. */
    private boolean mayBeShared(Type t) {
        if (t.getSort() == Type.ARRAY) {
            return t.getDescriptor().equals("[Ljava/lang/Object;"); // Those of String.format.
        }
        if (t.getSort() != Type.OBJECT) {
            return false;
        }
        String n = Program.realName(t.getInternalName());
        return n.equals("java/lang/Object")
                || n.equals("java/lang/Number")
                || n.equals("java/lang/CharSequence")
                || n.equals("java/lang/Iterable")
                || n.equals("java/lang/StringBuffer")
                || n.startsWith("java/util/") && !n.startsWith("java/util/function/")
                || ClassFacts.isGuest(t.getInternalName()) && facts.extendsTheJdk(t.getInternalName());
    }

    /**
     * A call that hands code not stepped inside an object it reads ({@code new ArrayList<>(queue)}, {@code
     * String.valueOf(counter)}, {@code queue + ""}): if it is one that threads share, a concurrent collection or an atomic,
     * the call reads it where nobody sees, so it is a step ({@link JdkCallsRt#jdkReads}).
     */
    void sharedGiven(MethodNode m, AbstractInsnNode call, String owner, String name, String desc, String where) {
        boolean concat = call.getOpcode() == Opcodes.INVOKEDYNAMIC;
        boolean changes = JdkMethods.changesFirst(owner, name);
        if (!concat && !changes && !JdkMethods.mayRead(owner, name)) {
            return;
        }
        Type[] args = Type.getArgumentTypes(desc);
        int first = 0;
        while (first < args.length && !mayBeShared(args[first])) {
            first++;
        }
        if (first == args.length) {
            return;
        }
        int site = sites.call(owner.replace('/', '.'), name.equals("<init>") ? JdkMethods.NEW : name, where, ctx.className());
        InsnList before = new InsnList();
        boolean ofObjects = owner.equals("java/util/Objects") && name.equals("equals");
        if (ofObjects || name.equals("equals") && desc.equals("(Ljava/lang/Object;)Z")) {
            before.add(new InsnNode(Opcodes.DUP2));
            before.add(new LdcInsnNode(site));
            before.add(hook(
                    JdkCallsRt.class,
                    ofObjects ? "jdkCompares" : "jdkComparesWith", "(Ljava/lang/Object;Ljava/lang/Object;I)V"));
            m.instructions.insertBefore(call, before);
            return;
        }
        if (first == args.length - 1) {
            before.add(new InsnNode(Opcodes.DUP));
            before.add(new LdcInsnNode(site));
            before.add(hook(
                    JdkCallsRt.class, changes && first == 0 ? "jdkChanges" : "jdkReads", "(Ljava/lang/Object;I)V"));
        } else {
            Operands held = Operands.take(m, args, first, before);
            for (int i = first; i < args.length; i++) {
                if (mayBeShared(args[i])) {
                    before.add(held.load(i));
                    before.add(new LdcInsnNode(site));
                    before.add(hook(
                            JdkCallsRt.class, changes && i == 0 ? "jdkChanges" : "jdkReads", "(Ljava/lang/Object;I)V"));
                }
            }
            held.back(before);
        }
        m.instructions.insertBefore(call, before);
    }

    /**
     * A copy's call that asks an element of its collection for its text, its hash or its equality: the element may be one
     * that threads share, an atomic say, whose own code is unseen ({@link JdkCallsRt#elementsText}). One at a time, as the
     * collection's code asks, so that another thread may come between two. Whether the call was replaced.
     */
    boolean elementRead(MethodNode m, MethodInsnNode call, String where) {
        String owner = Program.realName(call.owner);
        String hook = null;
        switch (call.name + call.desc.substring(0, call.desc.indexOf(')') + 1)) {
            case "append(Ljava/lang/Object;)" -> hook = owner.equals("java/lang/StringBuilder") ? "elementsText" : null;
            case "valueOf(Ljava/lang/Object;)" -> hook = owner.equals("java/lang/String") ? "elementsText" : null;
                // Not Collections': a wrapper's call on what it wraps, which the call on the wrapper was a step for.
            case "toString()" -> hook = owner.equals("java/lang/Object") && asksElements() ? "elementsText" : null;
            case "toString(Ljava/lang/Object;)" -> hook = owner.equals("java/util/Objects") ? "elementsText" : null;
            case "hashCode()" -> hook = owner.equals("java/lang/Object") ? "elementsHash" : null;
            case "hashCode(Ljava/lang/Object;)" -> hook =
                    owner.equals("java/util/Objects") ? "elementsHashOrZero" : null;
            case "equals(Ljava/lang/Object;)" -> hook = owner.equals("java/lang/Object") ? "elementsEquality" : null;
            case "equals(Ljava/lang/Object;Ljava/lang/Object;)" -> hook =
                    owner.equals("java/util/Objects") ? "elementsEquality" : null;
            default -> {}
        }
        if (hook == null || call.getOpcode() == Opcodes.INVOKESPECIAL) {
            return false;
        }
        int site = sites.call(owner.replace('/', '.'), call.name, where, ctx.className());
        if (hook.startsWith("elementsHash")) { // In place of the call, as Surrogates.hashCall's hook is.
            m.instructions.insertBefore(call, new LdcInsnNode(site));
            m.instructions.set(call, hook(JdkCallsRt.class, hook, "(Ljava/lang/Object;I)I"));
            return true;
        }
        boolean two = hook.equals("elementsEquality");
        InsnList before = new InsnList();
        before.add(new InsnNode(two ? Opcodes.DUP2 : Opcodes.DUP));
        before.add(new LdcInsnNode(site));
        before.add(hook(
                JdkCallsRt.class, hook, two ? "(Ljava/lang/Object;Ljava/lang/Object;I)V" : "(Ljava/lang/Object;I)V"));
        m.instructions.insertBefore(call, before);
        return false;
    }

    /**
     * The program's own {@code o.hashCode()}, of an object that may be a collection: its hash reads what it holds. In place of
     * the call, as {@link Surrogates#hashCall}'s hook is. Whether the call was replaced.
     */
    boolean programsHash(MethodNode m, MethodInsnNode call, String where) {
        if (call.getOpcode() != Opcodes.INVOKEVIRTUAL && call.getOpcode() != Opcodes.INVOKEINTERFACE
                || !call.name.equals("hashCode")
                || !call.desc.equals("()I")
                || !mayBeShared(Type.getObjectType(call.owner))) {
            return false;
        }
        int site = sites.call(Program.realName(call.owner).replace('/', '.'), call.name, where, ctx.className());
        m.instructions.insertBefore(call, new LdcInsnNode(site));
        m.instructions.set(call, hook(JdkCallsRt.class, "elementsHash", "(Ljava/lang/Object;I)I"));
        return true;
    }

    /** Whether the class's calls of {@code Object.toString} are on elements: java.util.concurrent's collections, and Arrays. */
    private boolean asksElements() {
        String c = Program.realName(ctx.className().replace('.', '/'));
        return c.startsWith("java/util/concurrent/") || c.equals("java/util/Arrays");
    }

    /**
     * A thread's own attributes, asked of it: what a log line or a thread name check does, mostly of the current
     * thread. No fence (as every other method of Thread is), and a step only where the thread is another
     * ({@link Threads#asks}): they synchronise with nothing the program would rely on. (The volatile ones, the name, priority and daemon flag, would pair with their setters, which
     * still are steps with a fence; a program passing data through a thread's name is not one this covers.)
     */
    private static final Set<String> THREAD_ATTRIBUTES = Set.of(
            "getName()Ljava/lang/String;",
            "getPriority()I",
            "isDaemon()Z",
            "isVirtual()Z",
            "getThreadGroup()Ljava/lang/ThreadGroup;",
            "toString()Ljava/lang/String;",
            "getContextClassLoader()Ljava/lang/ClassLoader;");

    /** The interfaces by which a copy may call a collection that threads share: a per-task executor's set of its threads. */
    private static final Set<String> COLLECTIONS = Set.of(
            "java/util/Collection", "java/util/Deque", "java/util/Iterator", "java/util/List", "java/util/Map", "java/util/Queue", "java/util/Set");

    /**
     * A call from a copy that is stepped inside into a class that isn't and that the JDK's threads meet in (the
     * {@code ConcurrentHashMap} that {@code java.util.logging} keeps its loggers in, the lock on its configuration): a
     * step, as the program's own call is, or a search wouldn't know that two threads meet there. Only the classes that
     * the table says synchronise. A call by an interface may be of any class: of {@code java.util.concurrent}'s, the
     * receiver says ({@link #copysInterfaceCall}); else only {@code LogManager}'s by {@code Map} is taken for one (its
     * listeners are in a {@code Collections.synchronizedMap}).
     */
    void copysCall(ClassNode cn, MethodNode m, MethodInsnNode call, String where) {
        if (call.getOpcode() == Opcodes.INVOKEINTERFACE
                && (Program.realName(call.owner).startsWith("java/util/concurrent/")
                        || COLLECTIONS.contains(Program.realName(call.owner)))) {
            copysInterfaceCall(cn, m, call, where);
            return;
        }
        String runs = inherited(call); // CountDownLatch.Sync's getState() is AbstractQueuedSynchronizer's.
        String owner = Program.realName(runs == null ? call.owner : runs);
        boolean listeners = call.getOpcode() == Opcodes.INVOKEINTERFACE
                && owner.equals("java/util/Map")
                && Program.realName(ctx.className()).equals("java/util/logging/LogManager");
        boolean meets = runs != null
                || call.getOpcode() == Opcodes.INVOKEVIRTUAL
                        && owner.startsWith("java/util/")
                        && !owner.equals("java/util/concurrent/TimeUnit")
                        && !owner.equals("java/util/concurrent/ThreadLocalRandom") // Each thread's own.
                        && program.jdk().reviewed(owner)
                        && program.jdk().callSynchronises(owner)
                        && !program.view(call.owner).steppedInside();
        if (!listeners && !meets) {
            return;
        }
        InsnList before = new InsnList();
        before.add(new LdcInsnNode(sites.call(owner.replace('/', '.'), call.name, where, ctx.className())));
        before.add(hook(JdkCallsRt.class, "copysCall", "(I)V"));
        m.instructions.insertBefore(call, before);
    }

    /**
     * What the code of a collection of {@code java.util.concurrent}'s asks what the program gave it for, and then keeps:
     * what {@code addAll} and {@code putAll} are given may be the program's own collection, which makes its elements as it is
     * asked for them.
     */
    private static final Set<String> GIVES = Set.of(
            "java/util/Iterator.next",
            "java/util/Collection.toArray",
            "java/util/Map$Entry.getKey",
            "java/util/Map$Entry.getValue");

    /**
     * Whether a call, in a copy that isn't stepped inside, may run the program's code to have something for a collection of
     * {@code java.util.concurrent}'s to keep: {@code computeIfAbsent}'s function.
     */
    boolean runsTheProgram(MethodInsnNode call) {
        if (call.getOpcode() != Opcodes.INVOKEINTERFACE
                || Type.getReturnType(call.desc).getSort() != Type.OBJECT
                        && Type.getReturnType(call.desc).getSort() != Type.ARRAY
                || !Program.realName(ctx.className()).startsWith("java/util/concurrent/")
                || !program.view(ctx.className()).callSynchronises()) {
            return false;
        }
        String owner = Program.realName(call.owner);
        return owner.startsWith("java/util/function/") || GIVES.contains(owner + "." + call.name);
    }

    /**
     * Around such a call: what the program's code did happens before what another thread does that finds the result in the
     * collection. The call into the collection published what came before it, not this ({@link JdkSync#goesOn}).
     */
    void programRan(MethodNode m, MethodInsnNode call, String where) {
        programRan(m, call, where, "programRan");
    }

    /**
     * As {@link #programRan}, for a call {@link #libraryMayRunTheProgram} says so of: a step only if the program's code took
     * some, once for the library's calls it returns through ({@link JdkSync#libraryGoesOn}).
     */
    void libraryRan(MethodNode m, MethodInsnNode call, String where) {
        programRan(m, call, where, "libraryRan");
    }

    private void programRan(MethodNode m, MethodInsnNode call, String where, String hook) {
        int before = m.maxLocals;
        m.maxLocals += 2;
        InsnList first = new InsnList();
        first.add(hook(JdkCallsRt.class, "steps", "()J"));
        first.add(new VarInsnNode(Opcodes.LSTORE, before));
        m.instructions.insertBefore(call, first);
        InsnList after = new InsnList();
        after.add(new VarInsnNode(Opcodes.LLOAD, before));
        after.add(new LdcInsnNode(sites.call(
                Program.realName(ctx.className()).replace('/', '.'), Lambdas.written(m.name), where, ctx.className())));
        after.add(hook(JdkCallsRt.class, hook, "(JI)V"));
        m.instructions.insert(call, after);
    }

    /**
     * Whether a call, in a library's class whose calls synchronise and that isn't stepped inside, may run the program's
     * code: by any interface ({@code Supplier.get}, the {@code List.get} of a list it was given), or of a method that a class
     * of the program's may override.
     */
    boolean libraryMayRunTheProgram(MethodInsnNode call) {
        return (call.getOpcode() == Opcodes.INVOKEINTERFACE
                        || call.getOpcode() == Opcodes.INVOKEVIRTUAL
                                && ClassFacts.isGuest(call.owner)
                                && !call.owner.startsWith(Program.SURROGATE))
                && program.view(ctx.className()).callSynchronises();
    }

    /** Before one of the {@link #THREAD_ATTRIBUTES} that has no hook of its own. */
    void threadSetting(MethodNode m, MethodInsnNode call) {
        if (THREAD_SETTINGS.contains(call.name + call.desc) && facts.isThread(call.owner)) {
            InsnList before = new InsnList();
            before.add(new InsnNode(Opcodes.DUP));
            before.add(hook(ThreadsRt.class, "threadAsked", "(Ljava/lang/Thread;)V"));
            m.instructions.insertBefore(call, before);
        } else if (call.name.equals("setPriority") && call.desc.equals("(I)V") && facts.isThread(call.owner)) {
            InsnList before = new InsnList();
            before.add(new InsnNode(Opcodes.DUP2));
            before.add(hook(ThreadsRt.class, "threadPriority", "(Ljava/lang/Thread;I)I"));
            before.add(new InsnNode(Opcodes.SWAP));
            before.add(new InsnNode(Opcodes.POP));
            m.instructions.insertBefore(call, before);
        }
    }

    private static final Set<String> THREAD_SETTINGS = Set.of(
            "getName()Ljava/lang/String;",
            "getPriority()I",
            "toString()Ljava/lang/String;",
            "getContextClassLoader()Ljava/lang/ClassLoader;");

    /**
     * After a {@code ClassValue.get}, whose code isn't the run's: it may have run the program's {@code computeValue}, and
     * have put what that made where other threads find it.
     */
    void classValue(MethodNode m, MethodInsnNode call) {
        if (call.name.equals("get")
                && call.desc.equals("(Ljava/lang/Class;)Ljava/lang/Object;")
                && facts.isA(call.owner, "java/lang/ClassValue")) {
            m.instructions.insert(call, hook(JdkCallsRt.class, "valueComputed", "()V"));
        }
    }

    /** Whether the copy being rewritten, of {@code in}, is one of {@code java.util.concurrent}'s that threads meet in. */
    private boolean meetsThreads(String in) {
        return in.startsWith("java/util/concurrent/")
                && program.view(ctx.className()).callSynchronises();
    }

    /** Whether a call is a concurrent collector's on the map it fills, which other threads may use meanwhile. */
    boolean collects(MethodInsnNode call) {
        return call.getOpcode() == Opcodes.INVOKEINTERFACE
                && Program.realName(call.owner).equals("java/util/concurrent/ConcurrentMap")
                && Program.realName(ctx.className()).equals("java/util/stream/Collectors");
    }

    /** Before it, a step: the element, or the key and value the program's functions made of it, are published through the map. */
    void collected(MethodNode m, MethodInsnNode call, String where) {
        InsnList before = new InsnList();
        before.add(new LdcInsnNode(sites.call("java.util.concurrent.ConcurrentMap", call.name, where, ctx.className())));
        before.add(new InsnNode(Opcodes.ICONST_1));
        before.add(hook(JdkCallsRt.class, "traversed", "(IZ)V"));
        m.instructions.insertBefore(call, before);
    }

    /**
     * The interfaces whose own code goes through a collection and runs the program's ({@code Iterator.forEachRemaining},
     * {@code Iterable.forEach}, {@code Collection.removeIf}): what it goes through may be one that threads meet in, or not.
     */
    private static final Set<String> TRAVERSALS =
            Set.of("java/util/Iterator", "java/lang/Iterable", "java/util/Collection");

    /**
     * Whether a call, in a copy that isn't stepped inside, runs the program's code on one element of a collection that may
     * change meanwhile, and then goes on to the next: {@code forEach}'s action, {@code replaceAll}'s function.
     */
    boolean traverses(MethodNode m, MethodInsnNode call) {
        String in = Program.realName(ctx.className());
        if (TRAVERSALS.contains(in) && asksForTheIterator(call)) {
            return true; // It may have looked for the first element already.
        }
        return call.getOpcode() == Opcodes.INVOKEINTERFACE
                && Program.realName(call.owner).startsWith("java/util/function/")
                && (TRAVERSALS.contains(in) || meetsThreads(in) && !in.startsWith("java/util/concurrent/CopyOnWrite"))
                && (call.desc.endsWith("V") || call.desc.endsWith("Z") || m.name.equals("replaceAll"));
    }

    private static boolean asksForTheIterator(MethodInsnNode call) {
        return call.name.equals("iterator") && call.desc.startsWith("()");
    }

    /**
     * After such a call, a step, as the {@code next} of a loop over the collection is: other threads may come between one
     * element and the next, and what they put there happens before the program's code finds it.
     */
    void traversed(MethodNode m, MethodInsnNode call, String where) {
        String in = Program.realName(ctx.className());
        InsnList after = new InsnList();
        boolean ofAnInterface = TRAVERSALS.contains(in);
        if (ofAnInterface) {
            after.add(new VarInsnNode(Opcodes.ALOAD, 0));
        }
        after.add(new LdcInsnNode(sites.call(in.replace('/', '.'), Lambdas.written(m.name), where, ctx.className())));
        // An action's is a look alone. After a function's or a test's the element may be replaced, or go.
        after.add(new InsnNode(
                call.desc.endsWith("V") || asksForTheIterator(call) ? Opcodes.ICONST_0 : Opcodes.ICONST_1));
        after.add(hook(JdkCallsRt.class, "traversed", ofAnInterface ? "(Ljava/lang/Object;IZ)V" : "(IZ)V"));
        m.instructions.insert(call, after);
    }

    /** A spliterator's methods that look at its collection: also for its size, which may be all of a queue's there will be. */
    private static final Set<String> LOOKS = Set.of("tryAdvance", "forEachRemaining", "estimateSize", "trySplit");

    /**
     * Where a copy's spliterator goes on to its next elements: a stream may have been made from it long before
     * ({@code s = queue.stream(); ...; s.count()}), and the call that runs it is on the stream, whose code nobody sees.
     */
    void traversalStarts(ClassNode cn, MethodNode m) {
        String in = Program.realName(cn.name);
        boolean byIterator = in.equals("java/util/Spliterators$IteratorSpliterator"); // An ArrayBlockingQueue's.
        if (!LOOKS.contains(m.name)
                || !byIterator && !meetsThreads(in)
                || cn.interfaces.stream().noneMatch(i -> Program.realName(i).equals("java/util/Spliterator"))
                || (m.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_BRIDGE)) != 0) {
            return;
        }
        InsnList first = new InsnList();
        if (byIterator) {
            first.add(new VarInsnNode(Opcodes.ALOAD, 0));
            first.add(new FieldInsnNode(Opcodes.GETFIELD, cn.name, "collection", collections(cn)));
        }
        first.add(new LdcInsnNode(sites.call(
                in.replace('/', '.'), m.name, in.substring(in.lastIndexOf('/') + 1) + "." + m.name, ctx.className())));
        first.add(hook(JdkCallsRt.class, "traversalStarts", byIterator ? "(Ljava/lang/Object;I)V" : "(I)V"));
        m.instructions.insert(first);
    }

    /** The type of its field {@code collection}: the run's copy's, or the JDK's. */
    private static String collections(ClassNode cn) {
        return cn.fields.stream()
                .filter(f -> f.name.equals("collection"))
                .findFirst()
                .orElseThrow()
                .desc;
    }

    /**
     * A copy's call by an interface of {@code java.util.concurrent}: an {@code ArrayBlockingQueue}'s {@code await}, which
     * lets go of the lock, an executor's {@code take} from its queue. A helper with the call's own shape, the receiver
     * first and the site last, asks what the receiver is, then makes the call.
     */
    private void copysInterfaceCall(ClassNode cn, MethodNode m, MethodInsnNode call, String where) {
        String desc = "(L" + call.owner + ";" + call.desc.substring(1, call.desc.indexOf(')')) + "I)"
                + Type.getReturnType(call.desc).getDescriptor();
        String name = HELPER + Integer.toHexString((call.owner + call.name + call.desc).hashCode());
        if (ctx.helpers().stream().noneMatch(h -> h.name.equals(name) && h.desc.equals(desc))) {
            MethodNode h = new MethodNode(
                    Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, name, desc, null, null);
            InsnList code = new InsnList();
            int slot = 0;
            Type[] args = Type.getArgumentTypes(desc);
            for (int i = 0; i < args.length - 1; i++) {
                code.add(new VarInsnNode(args[i].getOpcode(Opcodes.ILOAD), slot));
                slot += args[i].getSize();
            }
            h.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
            h.instructions.add(new VarInsnNode(Opcodes.ILOAD, slot));
            h.instructions.add(hook(JdkCallsRt.class, "copysInterfaceCall", "(Ljava/lang/Object;I)V"));
            h.instructions.add(code);
            h.instructions.add(new MethodInsnNode(call.getOpcode(), call.owner, call.name, call.desc, true));
            h.instructions.add(new InsnNode(Type.getReturnType(desc).getOpcode(Opcodes.IRETURN)));
            ctx.helpers().add(h);
        }
        InsnList code = new InsnList();
        code.add(new LdcInsnNode(
                sites.call(Program.realName(call.owner).replace('/', '.'), call.name, where, ctx.className())));
        code.add(new MethodInsnNode(
                Opcodes.INVOKESTATIC, cn.name, name, desc, (cn.access & Opcodes.ACC_INTERFACE) != 0));
        m.instructions.insert(call, code);
        m.instructions.remove(call);
    }

    /**
     * The class not stepped inside (a copy, the JDK's own, or a library's the scenario says so of) whose code a call
     * through a class that is runs, where threads may meet in it: a class of the program's, or a copy brought inside, that
     * extends it and doesn't override the method ({@code getState()} in an {@code AbstractQueuedSynchronizer}), or that
     * calls {@code super}'s: a copy's, or the JDK's own ({@code LongAdder}). Null for any other call.
     */
    private String inherited(MethodInsnNode call) {
        String runs = superOfTheJdks(call) ? call.owner : inheritedOutside(call);
        return runs != null && program.view(runs).callSynchronises() ? runs : null;
    }

    /**
     * Whether the program calls {@code super}'s method in a class of {@code java.util.concurrent}'s that is the JDK's own, not
     * a copy nor a worker thread.
     */
    private boolean superOfTheJdks(MethodInsnNode call) {
        return call.getOpcode() == Opcodes.INVOKESPECIAL
                && !ctx.isSurrogate()
                && !call.name.startsWith("<")
                && !ClassFacts.isGuest(call.owner)
                && call.owner.startsWith("java/util/concurrent/")
                && !call.owner.equals("java/util/concurrent/ForkJoinWorkerThread");
    }

    /** As {@link #inherited}, whether threads may meet in it or not ({@code add}, in a program class that extends ArrayList). */
    String inheritedOutside(MethodInsnNode call) {
        if (call.name.startsWith("<")
                || !ClassFacts.isGuest(call.owner)
                || !program.view(call.owner).steppedInside() && call.getOpcode() != Opcodes.INVOKESPECIAL) {
            return null;
        }
        String method = call.name + call.desc;
        if (call.getOpcode() == Opcodes.INVOKEINTERFACE) {
            return librarysInterface(call.owner, method);
        }
        String runs = facts.declaring(call.owner, method, false);
        if (runs != null && !ClassFacts.isGuest(runs) && call.getOpcode() != Opcodes.INVOKESTATIC) {
            // The JDK's class above the program's need not declare it: an interface of a library's may have the code.
            String of = librarysInterface(call.owner, method);
            runs = of == null ? runs : of;
        }
        if (runs == null
                || runs.startsWith("[")
                || facts.isThread(call.owner) && THREAD_ATTRIBUTES.contains(method)) {
            return null;
        }
        return program.view(runs).steppedInside() ? null : runs;
    }

    /**
     * The interface of a library that isn't stepped inside whose default method a call through {@code owner} may run: one
     * that declares it, where no class or interface of the program's that {@code owner} is does. Else null.
     */
    private String librarysInterface(String owner, String method) {
        String found = facts.interfaceWith(owner, method);
        return found != null && isLibrarys(found) ? found : null;
    }

    /** Whether a class is of a library that isn't stepped inside: the program's to the JVM, and no copy of the JDK's. */
    private boolean isLibrarys(String c) {
        return ClassFacts.isGuest(c)
                && !c.startsWith(Program.SURROGATE)
                && !program.view(c).steppedInside();
    }

    /** Whether a reference to {@code owner}'s {@code method} is to code where threads may meet, as a call of it would be. */
    boolean refersOutside(int opcode, String owner, String method, String desc, boolean itf) {
        if (ctx.atCalls() || !ClassFacts.isGuest(owner) || owner.startsWith(Program.SURROGATE)) {
            return false;
        }
        String runs = isLibrarys(owner) ? owner : inheritedOutside(new MethodInsnNode(opcode, owner, method, desc, itf));
        return runs != null && program.view(runs).callSynchronises();
    }

    /**
     * Before the program reads or writes a volatile field that a library's class declares, which isn't a location of the
     * run's: a step, as a call to a method that did it would be, since it may be how threads meet.
     */
    void librarysVolatile(MethodNode m, FieldInsnNode f, String declaring, String where) {
        if (ctx.atCalls() || !isLibrarys(declaring) || !program.view(declaring).callSynchronises()) {
            return;
        }
        InsnList before = new InsnList();
        before.add(new LdcInsnNode(sites.call(declaring.replace('/', '.'), f.name, where, ctx.className())));
        before.add(hook(JdkCallsRt.class, "jdkCall", "(I)V"));
        m.instructions.insertBefore(f, before);
    }

    /**
     * Before a call that runs code the program's class inherits from a copy whose use is checked ({@code add}, in a class
     * that extends ArrayList; {@code super.add} from its own): a use of the object, as a call on an ArrayList is one.
     */
    private void inheritedUse(MethodNode m, MethodInsnNode call, String where) {
        String runs = inheritedOutside(call);
        if (runs == null
                || ClassFacts.isGuest(runs) && !runs.startsWith(Program.SURROGATE) // A library's: as by its own type.
                || !program.view(runs).useSeen()) {
            return;
        }
        Type[] args = Type.getArgumentTypes(call.desc);
        InsnList before = new InsnList();
        Operands held = Operands.take(m, args, 0, before);
        before.add(new InsnNode(Opcodes.DUP));
        before.add(new LdcInsnNode(call.name + call.desc));
        before.add(new InsnNode(call.getOpcode() == Opcodes.INVOKESPECIAL ? Opcodes.ICONST_1 : Opcodes.ICONST_0));
        before.add(new LdcInsnNode(
                sites.call(Program.realName(runs).replace('/', '.'), call.name, where, ctx.className())));
        before.add(hook(JdkCallsRt.class, "inheritedUse", "(Ljava/lang/Object;Ljava/lang/String;ZI)V"));
        held.back(before);
        m.instructions.insertBefore(call, before);
    }

    /**
     * At a call on a StringBuilder, a SimpleDateFormat... that threads may share ({@link OutsideUses}), or one given one: a use
     * of the object. It goes before the call; or after it, where the call returns the object itself, which is then at hand,
     * unless a use is a step.
     */
    void outsideUse(MethodNode m, MethodInsnNode call, String where) {
        int site = sites.call(
                call.owner.replace('/', '.'), call.name.equals("<init>") ? "new" : call.name, where, ctx.className());
        MethodInsnNode use = hook(JdkCallsRt.class, "outsideUse", "(Ljava/lang/Object;I)V");
        Type[] args = Type.getArgumentTypes(call.desc);
        InsnList code = new InsnList();
        boolean on = call.getOpcode() == Opcodes.INVOKEVIRTUAL && OutsideUses.CLASSES.contains(call.owner);
        boolean given = false;
        for (Type t : args) {
            given |= OutsideUses.oneOf(t);
        }
        if (!given) {
            code.add(new InsnNode(Opcodes.DUP));
            code.add(new LdcInsnNode(site));
            code.add(use);
            if (args.length > 0
                    && !program.view(call.owner).useExplored()
                    && !program.view(call.owner).callSynchronises() // Else its fence would order the uses.
                    && OutsideUses.returnsItself(call)) {
                m.instructions.insert(call, code);
                return;
            }
        }
        if (args.length > 0) {
            Operands held = Operands.take(m, args, 0, code = new InsnList());
            if (on) {
                code.add(new InsnNode(Opcodes.DUP));
                code.add(new LdcInsnNode(site));
                code.add(use);
            }
            outsideGiven(args, held, site, code);
            held.back(code);
        }
        m.instructions.insertBefore(call, code);
    }

    private static void outsideGiven(Type[] args, Operands held, int site, InsnList code) {
        for (int i = 0; i < args.length; i++) {
            if (OutsideUses.oneOf(args[i])) {
                code.add(held.load(i));
                code.add(new LdcInsnNode(site));
                code.add(hook(JdkCallsRt.class, "outsideGiven", "(Ljava/lang/Object;I)V"));
            }
        }
    }

    /** At a string concatenation of one that threads may share: as {@link #outsideUse}. */
    void outsideJoined(MethodNode m, InvokeDynamicInsnNode join, String where) {
        InsnList code = new InsnList();
        Type[] args = Type.getArgumentTypes(join.desc);
        Operands held = Operands.take(m, args, 0, code);
        outsideGiven(args, held, sites.call("java.lang.String", "+", where, ctx.className()), code);
        held.back(code);
        m.instructions.insertBefore(join, code);
    }

    /**
     * A call from the program into code not stepped inside (the JDK's own, or a copy of it), as its {@link ClassView}
     * says: code whose calls don't synchronise (strings, collections, maths) runs as it is; code whose calls may (a
     * lock, an atomic, a concurrent map, I/O) is a place to switch threads, one step that may touch anything, and
     * under the JMM a fence. A virtual call is judged by its receiver's class, when it is made: a {@code Map} may be a
     * {@code ConcurrentHashMap}; a {@code HashMap}'s, if its use is checked or explored ({@link ClassView#useSeen}), is a use
     * of the object.
     */
    void unsteppedCall(ClassNode cn, MethodNode m, MethodInsnNode call, String where) {
        String owner = call.owner;
        if (locksUnseen(call)) {
            lockedCall(cn, m, call, where);
            return;
        }
        ClassView callee = program.view(owner);
        String runs = inherited(call);
        if (runs != null) {
            InsnList before = new InsnList();
            int site = sites.call(Program.realName(runs).replace('/', '.'), call.name, where, ctx.className());
            if (isLibrarys(runs)
                    && (call.getOpcode() == Opcodes.INVOKEVIRTUAL || call.getOpcode() == Opcodes.INVOKEINTERFACE)) {
                // A class of the program's further down may override it: the receiver says.
                Operands held = Operands.take(m, Type.getArgumentTypes(call.desc), 0, before);
                before.add(new InsnNode(Opcodes.DUP));
                before.add(new LdcInsnNode(call.name + call.desc));
                before.add(new LdcInsnNode(site));
                before.add(hook(JdkCallsRt.class, "libraryCall", "(Ljava/lang/Object;Ljava/lang/String;I)V"));
                held.back(before);
                m.instructions.insertBefore(call, before);
                return;
            }
            if (AtomicCalls.isAtomic(runs) && call.desc.startsWith("()")) { // toString, which reads what it holds.
                before.add(new InsnNode(Opcodes.DUP));
                before.add(new LdcInsnNode(site));
                before.add(hook(JdkCallsRt.class, "jdkVirtual", "(Ljava/lang/Object;I)V"));
                m.instructions.insertBefore(call, before);
                return;
            }
            before.add(new LdcInsnNode(site));
            before.add(hook(JdkCallsRt.class, "jdkCall", "(I)V"));
            m.instructions.insertBefore(call, before);
            return;
        }
        inheritedUse(m, call, where);
        // Through an interface of the program's that extends the JDK's, a call may run a JDK class's code: its receiver
        // says.
        boolean inheritedInterface = call.getOpcode() == Opcodes.INVOKEINTERFACE
                && callee.steppedInside()
                && !owner.startsWith(Program.SURROGATE)
                && facts.inheritedFromTheJdk(owner, call.name + call.desc);
        if (callee.steppedInside() && !inheritedInterface) {
            return; // The program's own code, or a copy brought inside: its own steps say what a call does.
        }
        // A copy's call that doesn't synchronise is made as it is; but a copied interface's (java.util inside) is
        // judged by its receiver, as the host's interface's is, and so is any call whose use is checked.
        if (callee.ownCopy()
                        && !callee.callSynchronises()
                        && !callee.useSeen()
                        && !facts.isInterface(Program.realName(owner))
                || owner.startsWith("[")
                || call.name.equals("<init>")
                || PROTECTED_OF_OBJECT.contains(call.name) && owner.equals("java/lang/Object")
                || owner.startsWith("jdk/internal/")
                || owner.startsWith("sun/")
                || owner.equals("java/lang/invoke/VarHandle")
                || owner.equals("java/util/concurrent/TimeUnit")
                || call.getOpcode() == Opcodes.INVOKESPECIAL
                || owner.equals("java/lang/Thread") && THREAD_ATTRIBUTES.contains(call.name + call.desc)) {
            return;
        }
        if (owner.equals("java/lang/invoke/MethodHandle")
                && (call.name.equals("invoke") || call.name.equals("invokeExact"))
                && call.desc.equals("()V")) {
            InsnList before = new InsnList();
            before.add(new InsnNode(Opcodes.DUP)); // Perhaps a fence's: the handle says.
            before.add(new LdcInsnNode(sites.call(owner.replace('/', '.'), call.name, where, ctx.className())));
            before.add(hook(JdkCallsRt.class, "handleCall", "(Ljava/lang/invoke/MethodHandle;I)V"));
            m.instructions.insertBefore(call, before);
            return;
        }
        // A final class's call runs its own code, so the class says what it is; unless it takes a monitor
        // (StringBuffer's synchronized methods), which the receiver's helper takes the sandbox's around.
        boolean byReceiver = call.getOpcode() != Opcodes.INVOKESTATIC
                && (inheritedInterface || callee.ownCopy() || !facts.finalJdkClass(owner) || facts.locksMonitor(owner));
        if (!byReceiver) {
            if (callee.callSynchronises()) {
                InsnList before = new InsnList();
                before.add(new LdcInsnNode(sites.call(owner.replace('/', '.'), call.name, where, ctx.className())));
                before.add(hook(JdkCallsRt.class, "jdkCall", "(I)V"));
                m.instructions.insertBefore(call, before);
            }
            return;
        }
        lockedCall(cn, m, call, where);
    }

    /**
     * Whether a call by {@code super}, or by the program's class that extends the JDK's and has the method from it, runs code of
     * the JDK's that takes the object's real monitor. Not a Throwable's, which runs no code of the program's under it.
     */
    private boolean locksUnseen(MethodInsnNode call) {
        boolean ofSuper = call.getOpcode() == Opcodes.INVOKESPECIAL;
        if (!ofSuper && call.getOpcode() != Opcodes.INVOKEVIRTUAL
                || call.name.startsWith("<")
                || call.owner.startsWith("[")
                || !ofSuper && !ClassFacts.isGuest(call.owner)) {
            return false;
        }
        String method = call.name + call.desc;
        String runs = facts.declaring(call.owner, method, false);
        return !ClassFacts.isGuest(runs)
                && facts.locksMonitor(runs, method)
                && !facts.locksMonitor("java/lang/Throwable", method);
    }

    /**
     * Makes a call by a helper with the call's own shape, the receiver first and the site last, that asks about the receiver,
     * takes the monitor the JDK's code would, and then makes the call. One by {@code super} needs a helper that isn't static.
     */
    private void lockedCall(ClassNode cn, MethodNode m, MethodInsnNode call, String where) {
        String owner = call.owner;
        boolean ofSuper = call.getOpcode() == Opcodes.INVOKESPECIAL;
        boolean itf = call.getOpcode() == Opcodes.INVOKEINTERFACE;
        String shape = call.desc.substring(1, call.desc.indexOf(')')) + "I)"
                + Type.getReturnType(call.desc).getDescriptor();
        String withReceiver = "(L" + (ofSuper ? cn.name : owner) + ";" + shape;
        String desc = ofSuper ? "(" + shape : withReceiver;
        String name = HELPER + Integer.toHexString((call.getOpcode() + owner + call.name + call.desc).hashCode());
        boolean exists = false;
        for (MethodNode h : ctx.helpers()) {
            exists |= h.name.equals(name) && h.desc.equals(desc);
        }
        if (!exists) {
            int access = Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNTHETIC | (ofSuper ? 0 : Opcodes.ACC_STATIC);
            MethodNode h = new MethodNode(access, name, desc, null, null);
            Type[] args = Type.getArgumentTypes(withReceiver);
            // The receiver's treatment; and if the method takes the receiver's real monitor (or a wrapper's
            // mutex), the sandbox's monitor on it around the call, so no guest thread ever waits on the real one.
            int lock = 0;
            Object[] frame = new Object[args.length];
            for (int i = 0; i < args.length - 1; i++) {
                frame[i] = switch (args[i].getSort()) {
                    case Type.BOOLEAN, Type.BYTE, Type.CHAR, Type.SHORT, Type.INT -> Opcodes.INTEGER;
                    case Type.FLOAT -> Opcodes.FLOAT;
                    case Type.LONG -> Opcodes.LONG;
                    case Type.DOUBLE -> Opcodes.DOUBLE;
                    case Type.ARRAY -> args[i].getDescriptor();
                    default -> args[i].getInternalName();
                };
                lock += args[i].getSize();
            }
            frame[args.length - 1] = Opcodes.INTEGER; // The site.
            lock += 1;
            Object[] withLock = Arrays.copyOf(frame, frame.length + 1);
            withLock[frame.length] = "java/lang/Object";
            InsnList code = h.instructions;
            code.add(new VarInsnNode(Opcodes.ALOAD, 0));
            code.add(new LdcInsnNode(call.name + call.desc));
            code.add(new VarInsnNode(Opcodes.ILOAD, lock - 1));
            code.add(hook(
                    JdkCallsRt.class,
                    ofSuper ? "jdkSuperLock" : "jdkLock",
                    "(Ljava/lang/Object;Ljava/lang/String;I)Ljava/lang/Object;"));
            code.add(new VarInsnNode(Opcodes.ASTORE, lock));
            LabelNode start = new LabelNode(), end = new LabelNode(), handler = new LabelNode();
            code.add(start);
            int slot = 0;
            for (Type arg : args) {
                if (arg.getSort() == Type.ARRAY) { // Read as memory has it now, after the call's step.
                    code.add(new VarInsnNode(Opcodes.ALOAD, slot));
                    code.add(new InsnNode(Opcodes.ACONST_NULL));
                    code.add(new InsnNode(Opcodes.ICONST_0));
                    code.add(new VarInsnNode(Opcodes.ILOAD, lock - 1));
                    code.add(hook(JdkCallsRt.class, "copyReadsArrays", "(Ljava/lang/Object;Ljava/lang/Object;ZI)V"));
                } else if (slot > 0 && isBuffer(arg)) { // The receiver's step has said what is done with its own.
                    code.add(new VarInsnNode(Opcodes.ALOAD, slot));
                    code.add(hook(JdkCallsRt.class, "callReadsBuffer", "(Ljava/nio/Buffer;)V"));
                }
                slot += arg.getSize();
            }
            slot = 0;
            for (int i = 0; i < args.length - 1; i++) {
                code.add(new VarInsnNode(args[i].getOpcode(Opcodes.ILOAD), slot));
                slot += args[i].getSize();
            }
            code.add(new MethodInsnNode(call.getOpcode(), owner, call.name, call.desc, itf));
            code.add(end);
            if (JdkSync.mayOnlyLook(call.name, call.desc)) {
                boolean reference = call.desc.endsWith(";");
                if (reference || call.desc.endsWith("Z")) {
                    code.add(new InsnNode(Opcodes.DUP));
                } else {
                    code.add(new InsnNode(Opcodes.ICONST_1)); // A count: a look, whatever it is.
                }
                code.add(new LdcInsnNode(call.name));
                code.add(hook(
                        JdkCallsRt.class,
                        "jdkGave",
                        reference ? "(Ljava/lang/Object;Ljava/lang/String;)V" : "(ZLjava/lang/String;)V"));
            }
            code.add(new VarInsnNode(Opcodes.ALOAD, lock));
            code.add(hook(JdkCallsRt.class, "jdkUnlock", "(Ljava/lang/Object;)V"));
            code.add(new InsnNode(Type.getReturnType(desc).getOpcode(Opcodes.IRETURN)));
            code.add(handler);
            if ((cn.version & 0xffff) >= Opcodes.V1_6) {
                code.add(new FrameNode(
                        Opcodes.F_FULL, withLock.length, withLock, 1, new Object[] {"java/lang/Throwable"}));
            }
            code.add(new VarInsnNode(Opcodes.ALOAD, lock));
            code.add(hook(JdkCallsRt.class, "jdkUnlock", "(Ljava/lang/Object;)V"));
            code.add(new InsnNode(Opcodes.ATHROW));
            h.tryCatchBlocks.add(new TryCatchBlockNode(start, end, handler, null));
            ctx.helpers().add(h);
        }
        InsnList code = new InsnList();
        code.add(new LdcInsnNode(sites.call(owner.replace('/', '.'), call.name, where, ctx.className())));
        code.add(new MethodInsnNode(
                ofSuper ? Opcodes.INVOKESPECIAL : Opcodes.INVOKESTATIC,
                cn.name,
                name,
                desc,
                (cn.access & Opcodes.ACC_INTERFACE) != 0));
        m.instructions.insert(call, code);
        m.instructions.remove(call);
    }
}

package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.ClassFacts.isGuest;
import static nz.rd.determino.internal.sandbox.Hooks.hook;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import nz.rd.determino.internal.jdk.JdkClasses;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * How the JDK's code that runs inside, as copies under {@code determino/surrogate/}, still reaches what it did when it
 * was the JDK's own: the fields, constructors and methods of JDK classes left outside that only their package may use
 * (linked by {@link nz.rd.determino.internal.jdk.Bridges}), the types a copy can't name, and the few calls a copy makes that need the run's own.
 */
final class Surrogates {
    private final RewriteContext ctx;
    private final ClassFacts facts;
    private final LoggingCopy logging;
    private final Program program;

    Surrogates(RewriteContext ctx, LoggingCopy logging) {
        this.ctx = ctx;
        this.program = ctx.program;
        this.facts = ctx.facts;
        this.logging = logging;
    }

    /**
     * A call in a copy that needs what the copy had as the JDK's: the run's own for a few ({@link #surrogateSpecialCase}),
     * the access its package had, or a link by {@link nz.rd.determino.internal.jdk.Bridges} where the copy can't name what it calls. Says whether.
     */
    boolean call(MethodNode m, MethodInsnNode call) {
        if (ctx.isSurrogate() && surrogateSpecialCase(m, call)) {
            return true;
        }
        if (ctx.isSurrogate()
                && call.getOpcode() == Opcodes.INVOKESTATIC
                && call.owner.equals("java/lang/invoke/MethodHandles")
                && call.name.equals("privateLookupIn")) {
            // JDK code may look inside java.base (Striped64 at Thread's probe); a copy outside it gets the access it
            // had.
            m.instructions.set(call, hook(LinkageRt.class, "privateLookupIn", call.desc));
            return true;
        }
        if (ctx.isSurrogate() && bridgeUnreachable(m, call)) {
            return true;
        }
        if (ctx.isSurrogate()
                && (call.getOpcode() == Opcodes.INVOKEVIRTUAL || call.getOpcode() == Opcodes.INVOKEINTERFACE)
                && call.owner.startsWith("jdk/internal/")
                && !call.owner.startsWith("jdk/internal/misc/")
                && !facts.typeAccessible(call.owner)) {
            // A method of the JDK's internals on an object of theirs (JDK 25's DoubleToDecimal.putDecimal, on the
            // instance its static holds): linked for it, the object held as an Object.
            String desc = "(L" + call.owner + ";" + call.desc.substring(1);
            m.instructions.set(
                    call,
                    new InvokeDynamicInsnNode(call.name, nameable(desc), BRIDGE_AS, "virtual", call.owner, call.desc));
            return true;
        }
        if (ctx.isSurrogate()
                && call.getOpcode() == Opcodes.INVOKESTATIC
                && (call.owner.startsWith("jdk/internal/") || call.owner.startsWith("sun/"))) {
            // A copy outside java.base can't name the JDK's internals: the call is linked for it by
            // Bridges, with the same stack effect (pure ctx.helpers() such as RandomSupport.mixMurmur64).
            m.instructions.set(call, new InvokeDynamicInsnNode(call.name, call.desc, BRIDGE, "static", call.owner));
            return true;
        }
        return false;
    }

    /**
     * A copy's call of a method of a JDK class left outside that only its own package may call (PrintStream calling
     * BufferedWriter.flushBuffer, SimpleDateFormat calling Format.FieldDelegate's, Arrays calling ArrayPrefixHelpers'):
     * the copy had that access when it was the JDK's, and is linked to it. Says whether.
     */
    boolean bridgeUnreachable(MethodNode m, MethodInsnNode call) {
        if (!(call.getOpcode() == Opcodes.INVOKEVIRTUAL
                        || call.getOpcode() == Opcodes.INVOKESTATIC
                        || call.getOpcode() == Opcodes.INVOKEINTERFACE)
                || call.owner.startsWith(Program.SURROGATE)
                || isGuest(call.owner)
                || call.owner.startsWith("[")
                || !facts.unreachable(call)) {
            return false;
        }
        boolean isStatic = call.getOpcode() == Opcodes.INVOKESTATIC;
        String desc = isStatic ? call.desc : "(L" + call.owner + ";" + call.desc.substring(1);
        String named = nameable(desc);
        m.instructions.set(
                call,
                named.equals(desc)
                        ? new InvokeDynamicInsnNode(
                                call.name, desc, BRIDGE, isStatic ? "static" : "virtual", call.owner)
                        // A call site can't name a type only its package may (Format.FieldDelegate): held as an
                        // object.
                        : new InvokeDynamicInsnNode(
                                call.name, named, BRIDGE_AS, isStatic ? "static" : "virtual", call.owner, call.desc));
        return true;
    }

    /** Whether a JDK class implements an interface the run copies and doesn't step inside (java.util inside). */
    private boolean implementsCopied(String jdkClass) {
        try {
            for (Class<?> c = Class.forName(jdkClass.replace('/', '.'), false, ClassLoader.getPlatformClassLoader());
                    c != null;
                    c = c.getSuperclass()) {
                for (Class<?> i : c.getInterfaces()) {
                    if (!program.view(Program.SURROGATE + i.getName().replace('.', '/'))
                            .steppedInside()) {
                        return true;
                    }
                }
            }
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
        return false;
    }

    /**
     * A copy's access to a field it inherits from the JDK's own class, which it can't reach from outside the
     * package it came from ({@code ArrayList$Itr} reading {@code AbstractList.modCount}): linked for it by an
     * invokedynamic bridge ({@code Bridges}), with the same stack effect. Not a location: the field is the real JDK class's.
     */
    boolean bridgeField(MethodNode m, FieldInsnNode f, String jdkClass) {
        Field field = null;
        try {
            for (Class<?> c = Class.forName(jdkClass.replace('/', '.'), false, ClassLoader.getPlatformClassLoader());
                    c != null && field == null;
                    c = c.getSuperclass()) {
                for (Field d : c.getDeclaredFields()) {
                    if (d.getName().equals(f.name)) {
                        field = d;
                    }
                }
            }
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
        if (field == null
                || Modifier.isPublic(field.getModifiers())
                        && Modifier.isPublic(field.getDeclaringClass().getModifiers())
                        && facts.typeAccessible(jdkClass)) {
            return false;
        }
        String owner = field.getDeclaringClass().getName().replace('.', '/');
        String kind;
        String desc;
        switch (f.getOpcode()) {
            case Opcodes.GETFIELD -> {
                kind = "getfield";
                desc = "(L" + f.owner + ";)" + f.desc;
            }
            case Opcodes.PUTFIELD -> {
                kind = "putfield";
                desc = "(L" + f.owner + ";" + f.desc + ")V";
            }
            case Opcodes.GETSTATIC -> {
                kind = "getstatic";
                desc = "()" + f.desc;
            }
            default -> {
                kind = "putstatic";
                desc = "(" + f.desc + ")V";
            }
        }
        String named = nameable(desc);
        if (kind.startsWith("get")
                && !named.endsWith(f.desc)
                && Type.getType(f.desc).getSort() == Type.OBJECT) {
            // What the copy goes on with may be the class it can name above (US_ASCII, used as a Charset).
            named = named.substring(0, named.indexOf(')') + 1) + "L"
                    + nameableAbove(field.getType()).getName().replace('.', '/') + ";";
        }
        m.instructions.set(
                f,
                named.equals(desc)
                        ? new InvokeDynamicInsnNode(f.name, desc, BRIDGE, kind, owner)
                        // A field whose type (or owner) a copy can't name (JDK 25's DoubleToDecimal.LATIN1): held as an
                        // object, or as the class above it that a copy can name.
                        : new InvokeDynamicInsnNode(f.name, named, BRIDGE_AS, kind, owner, desc));
        return true;
    }

    /**
     * A copy's {@code new} of a JDK class it can no longer name ({@code AbstractStringBuilder.chars()} making a
     * {@code StringUTF16.CharsSpliterator}, {@code Arrays.LegacyMergeSort} a {@code GetBooleanAction}), or by a
     * constructor it can no longer call ({@link ClassFacts#unreachableConstructor}): the {@code NEW}, {@code DUP} and
     * constructor call become one call of the constructor, linked for it by
     * {@link nz.rd.determino.internal.jdk.Bridges}, an object of a class it can't name held as an {@code Object}.
     * Only where nothing between them is a branch target (no stack map frame holds the uninitialised object).
     *
     * @param internals whether a class of {@code sun.} or {@code jdk.internal.} is bridged too: for a copy not stepped inside,
     *     whose code is otherwise left as it is. A full copy's later calls on such an object are not bridged, so it
     *     must go on naming the class (the HTTP client's {@code new HeaderParser}).
     */
    void bridgeConstructors(MethodNode m, boolean internals) {
        boolean bridgedNew = false;
        for (AbstractInsnNode insn : m.instructions.toArray()) {
            if (!(insn instanceof TypeInsnNode t)
                    || t.getOpcode() != Opcodes.NEW
                    || !internals
                            && !facts.typeAccessible(t.desc)
                            && (t.desc.startsWith("jdk/internal/") || t.desc.startsWith("sun/"))
                            // Given at once to doPrivileged: Arrays.LegacyMergeSort's GetBooleanAction.
                            && !t.desc.startsWith("sun/security/action/")
                    || t.getNext() == null
                    || t.getNext().getOpcode() != Opcodes.DUP) {
                continue;
            }
            int depth = 0;
            MethodInsnNode init = null;
            for (AbstractInsnNode i = t.getNext().getNext(); i != null && init == null; i = i.getNext()) {
                if (i instanceof FrameNode) {
                    break;
                } else if (i.getOpcode() == Opcodes.NEW) {
                    depth++;
                } else if (i instanceof MethodInsnNode c
                        && c.getOpcode() == Opcodes.INVOKESPECIAL
                        && c.name.equals("<init>")) {
                    if (depth == 0) {
                        init = c.owner.equals(t.desc) ? c : null;
                        break;
                    }
                    depth--;
                }
            }
            if (init == null || facts.typeAccessible(t.desc) && !facts.unreachableConstructor(init)) {
                continue;
            }
            String real = init.desc;
            String desc = nameable(real.substring(0, real.indexOf(')') + 1) + "L" + t.desc + ";");
            m.instructions.remove(t.getNext());
            m.instructions.remove(t);
            InvokeDynamicInsnNode made = new InvokeDynamicInsnNode("new", desc, BRIDGE_AS, "new", init.owner, real);
            m.instructions.set(init, made);
            if (implementsCopied(init.owner)) {
                // A JDK object of its own package's that is a collection's interface (String's CharsSpliterator, made
                // by a copy of AbstractStringBuilder): the run's interface, with java.util inside.
                InsnList cross = new InsnList();
                cross.add(new LdcInsnNode(Type.getObjectType(ctx.className())));
                cross.add(new MethodInsnNode(
                        Opcodes.INVOKESTATIC,
                        Type.getInternalName(SeamsRt.class),
                        "asRun",
                        "(Ljava/lang/Object;Ljava/lang/Class;)Ljava/lang/Object;",
                        false));
                m.instructions.insert(made, cross);
            }
            bridgedNew = true;
        }
        if (bridgedNew) {
            // Such an object is held as an Object, so the stack map frames say so too: it is used only through bridges.
            for (AbstractInsnNode insn : m.instructions) {
                if (insn instanceof FrameNode frame) {
                    for (List<Object> types : Arrays.asList(frame.local, frame.stack)) {
                        for (int i = 0; types != null && i < types.size(); i++) {
                            if (types.get(i) instanceof String type && !facts.typeAccessible(type)) {
                                types.set(i, "java/lang/Object");
                            }
                        }
                    }
                }
            }
        }
    }

    /** The closest superclass of {@code c} that a copy can name. */
    private Class<?> nameableAbove(Class<?> c) {
        while (c != null && !facts.typeAccessible(c.getName().replace('.', '/'))) {
            c = c.getSuperclass();
        }
        return c == null ? Object.class : c;
    }

    /** {@code desc} with each class a copy can't name ({@link ClassFacts#typeAccessible}) as {@code Object}. */
    private String nameable(String desc) {
        Matcher t = Pattern.compile("L([^;]+);").matcher(desc);
        StringBuilder sb = new StringBuilder();
        while (t.find()) {
            t.appendReplacement(
                    sb, Matcher.quoteReplacement(facts.typeAccessible(t.group(1)) ? t.group() : "Ljava/lang/Object;"));
        }
        return t.appendTail(sb).toString();
    }

    static String unnamed(String desc) {
        return desc.replaceAll("Ljdk/internal/[^;]*;", "Ljava/lang/Object;");
    }

    static final Handle BRIDGE_AS = new Handle(
            Opcodes.H_INVOKESTATIC,
            "nz/rd/determino/internal/jdk/Bridges",
            "linkAs",
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/invoke/CallSite;",
            false);

    static final Handle BRIDGE = new Handle(
            Opcodes.H_INVOKESTATIC,
            "nz/rd/determino/internal/jdk/Bridges",
            "link",
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/invoke/CallSite;",
            false);

    /**
     * JDK internals a surrogate must not reach, case by case, each
     * replaced by code with the same stack effect. Thread containers and {@code JavaLangAccess}: how the JDK's
     * executors start and track their threads. Starting one is the sandbox's own {@code Thread.start}; the
     * containers aren't needed, so they are nulls. Registrations with {@code SharedSecrets} are dropped: they
     * would put this run's classes into the host's JDK.
     */
    static final String TLR_SURROGATE = Program.SURROGATE + "java/util/concurrent/ThreadLocalRandom";

    /**
     * A copy outside {@code java.base} can't name the JDK's unexported types ({@code jdk.internal.math.DoubleToDecimal},
     * which JDK 25's {@code AbstractStringBuilder} keeps in a static and calls). Where such a value only passes
     * through the copy (a field of a copy, a stack map frame), it is held as an {@code Object}; the members of the
     * JDK's own classes it reaches are linked for it ({@link #bridgeField}, the virtual calls in {@code rewrite}).
     */
    void eraseUnnameable(ClassNode cn) {
        for (FieldNode f : cn.fields) {
            if (internalUnnameable(f.desc)) {
                f.desc = "Ljava/lang/Object;";
                f.signature = null;
            }
        }
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode insn : m.instructions.toArray()) {
                if (insn instanceof FieldInsnNode f
                        && f.owner.startsWith(Program.SURROGATE)
                        && internalUnnameable(f.desc)) {
                    f.desc = "Ljava/lang/Object;";
                } else if (insn instanceof FrameNode frame) {
                    for (List<Object> types : Arrays.asList(frame.local, frame.stack)) {
                        for (int i = 0; types != null && i < types.size(); i++) {
                            if (types.get(i) instanceof String t
                                    && t.startsWith("jdk/internal/")
                                    && !t.startsWith("jdk/internal/misc/")
                                    && !facts.typeAccessible(t)) {
                                types.set(i, "java/lang/Object");
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * A field type of the JDK's internals that a copy can't name, and that no case of its own handles
     * ({@code jdk.internal.misc}'s Unsafe has {@link AtomicCalls#internalUnsafe}).
     */
    private boolean internalUnnameable(String desc) {
        if (!desc.startsWith("Ljdk/internal/") || desc.startsWith("Ljdk/internal/misc/")) {
            return false;
        }
        return !facts.typeAccessible(desc.substring(1, desc.length() - 1));
    }

    private boolean surrogateSpecialCase(MethodNode m, MethodInsnNode call) {
        if (JdkClasses.isSharedStandIn(call.owner)) {
            return true; // The sandbox's own stand-in, called as it is.
        }
        if (ctx.isLogging() && logging.specialCase(m, call)) {
            return true;
        }
        InsnList code = new InsnList();
        switch (call.owner + "." + call.name + call.desc) {
            case "jdk/internal/vm/SharedThreadContainer.create(Ljava/lang/String;)Ljdk/internal/vm/SharedThreadContainer;",
                    "jdk/internal/vm/ThreadContainers.registerContainer(Ljdk/internal/vm/ThreadContainer;)Ljava/lang/Object;" -> {
                code.add(new InsnNode(Opcodes.POP));
                code.add(new InsnNode(Opcodes.ACONST_NULL));
            }
            case "jdk/internal/vm/SharedThreadContainer.start(Ljava/lang/Thread;)V" -> {
                code.add(new InsnNode(Opcodes.SWAP));
                code.add(new InsnNode(Opcodes.POP));
                code.add(hook(ThreadsRt.class, "threadStart", "(Ljava/lang/Thread;)V"));
            }
            case "jdk/internal/access/JavaLangAccess.start(Ljava/lang/Thread;Ljdk/internal/vm/ThreadContainer;)V" -> {
                code.add(new InsnNode(Opcodes.POP));
                code.add(new InsnNode(Opcodes.SWAP));
                code.add(new InsnNode(Opcodes.POP));
                code.add(hook(ThreadsRt.class, "threadStart", "(Ljava/lang/Thread;)V"));
            }
                // The JDK's streams lock with a lock of its own unless subclassed: none, so they synchronise on
                // themselves,
                // which is a monitor of the run's that the program can hold too.
            case "jdk/internal/misc/InternalLock.newLockOrNull()Ljdk/internal/misc/InternalLock;" -> code.add(
                    new InsnNode(Opcodes.ACONST_NULL));
            case "jdk/internal/vm/SharedThreadContainer.close()V",
                    "jdk/internal/vm/ThreadContainers.deregisterContainer(Ljava/lang/Object;)V" -> code.add(
                    new InsnNode(Opcodes.POP));
                // A copy's @CallerSensitive method isn't one: its caller comes from a walk of the stack.
            case "jdk/internal/reflect/Reflection.getCallerClass()Ljava/lang/Class;" -> code.add(
                    hook(LinkageRt.class, "surrogateCallerClass", "()Ljava/lang/Class;"));
                // A native method of the original's, which a copy doesn't have: every JVM this runs on has 8-byte CAS.
            case "determino/surrogate/java/util/concurrent/atomic/AtomicLong.VMSupportsCS8()Z" -> code.add(
                    new InsnNode(Opcodes.ICONST_1));
            case "jdk/internal/access/JavaLangAccess.allowSecurityManager()Z" -> {
                code.add(new InsnNode(Opcodes.POP));
                code.add(new InsnNode(Opcodes.ICONST_0));
            }
                // A thread of the run's is its own carrier (a virtual thread's carriers are counted, not threads:
                // Machine.mount).
            case "jdk/internal/access/JavaLangAccess.currentCarrierThread()Ljava/lang/Thread;" -> {
                code.add(new InsnNode(Opcodes.POP));
                code.add(hook(ThreadsRt.class, "currentThread", "()Ljava/lang/Thread;"));
            }
            case "jdk/internal/access/SharedSecrets.getJavaLangAccess()Ljdk/internal/access/JavaLangAccess;" -> code
                    .add(new InsnNode(Opcodes.ACONST_NULL));
                // EnumMap's and EnumSet's, and StringJoiner's.
            case "jdk/internal/access/JavaLangAccess.getEnumConstantsShared(Ljava/lang/Class;)[Ljava/lang/Enum;" -> code
                    .add(hook(
                    LinkageRt.class, "enumConstants", "(Ljava/lang/Object;Ljava/lang/Class;)[Ljava/lang/Enum;"));
            case "jdk/internal/access/JavaLangAccess.join(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/String;I)Ljava/lang/String;" -> code
                    .add(hook(LinkageRt.class, "join", "(Ljava/lang/Object;" + call.desc.substring(1)));
                // From JDK 25 the JDK's classes find their VarHandles through MhUtil, not Lookup.findVarHandle:
                // recorded
                // with the field they are of, as Lookup's are (an inherited field's, LongAdder's base, can't describe
                // itself).
            case "jdk/internal/invoke/MhUtil.findVarHandle(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/VarHandle;" -> code
                    .add(hook(AtomicsRt.class, "findVarHandle", call.desc));
            case "jdk/internal/invoke/MhUtil.findVarHandle(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/VarHandle;" -> code
                    .add(hook(AtomicsRt.class, "findOwnVarHandle", call.desc));
                // JDK 25's Striped64 (LongAdder and the rest): a thread's probe, from the copy of ThreadLocalRandom.
            case "jdk/internal/access/SharedSecrets.getJavaUtilConcurrentTLRAccess()Ljdk/internal/access/JavaUtilConcurrentTLRAccess;" -> code
                    .add(new InsnNode(Opcodes.ACONST_NULL));
            case "jdk/internal/access/JavaUtilConcurrentTLRAccess.getThreadLocalRandomProbe()I" -> {
                code.add(new InsnNode(Opcodes.POP));
                code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, TLR_SURROGATE, "getProbe", "()I", false));
            }
            case "jdk/internal/access/JavaUtilConcurrentTLRAccess.advanceThreadLocalRandomProbe(I)I" -> {
                code.add(new InsnNode(Opcodes.SWAP));
                code.add(new InsnNode(Opcodes.POP));
                code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, TLR_SURROGATE, "advanceProbe", "(I)I", false));
            }
                // A collection's readObject checks an array's length against the host's deserialization filter, through
                // an interface a copy outside java.base can't reach: not checked (the run sets no filter of its own).
            case "jdk/internal/access/SharedSecrets.getJavaObjectInputStreamAccess()Ljdk/internal/access/JavaObjectInputStreamAccess;" -> code
                    .add(new InsnNode(Opcodes.ACONST_NULL));
            case "jdk/internal/access/JavaObjectInputStreamAccess.checkArray(Ljava/io/ObjectInputStream;Ljava/lang/Class;I)V" -> {
                code.add(new InsnNode(Opcodes.POP));
                code.add(new InsnNode(Opcodes.POP2));
                code.add(new InsnNode(Opcodes.POP));
            }
            default -> {
                if (call.owner.equals("jdk/internal/access/SharedSecrets")
                        && call.name.startsWith("set")
                        && Type.getArgumentTypes(call.desc).length == 1
                        && call.desc.endsWith(")V")) {
                    code.add(new InsnNode(Opcodes.POP)); // A copy registering itself would rewire the host's JDK.
                } else {
                    return false;
                }
            }
        }
        m.instructions.insert(call, code);
        m.instructions.remove(call);
        return true;
    }

    private static final String IMMUTABLES = Program.SURROGATE + "java/util/ImmutableCollections";

    /**
     * java.util's copies where they reach the JDK's own collections: a list made from a trusted array
     * ({@code Stream.toList}, {@code Collectors.toUnmodifiableList}) is made by the copy of {@code
     * ImmutableCollections} (made public for the streams' package), not by the host's through {@code SharedSecrets};
     * its CDS field is final; and the salt that orders its sets and
     * maps is the run's ({@link SeedsRt#immutablesSalt}), not one from the host's clock.
     */
    void collectionAccess(ClassNode cn) {
        if (!program.hasSurrogate("java/util/ImmutableCollections")) {
            return;
        }
        if (cn.interfaces.removeIf(i -> !facts.typeAccessible(i))) {
            cn.signature = null; // ImmutableCollections.Access: the JDK's wiring, which a copy takes no part in.
        }
        if (cn.name.equals(IMMUTABLES)) {
            cn.access = (cn.access & ~(Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED)) | Opcodes.ACC_PUBLIC;
            for (FieldNode f : cn.fields) {
                if (f.name.equals("archivedObjects")) {
                    // Its <clinit> writes it once, with the empty collections it keeps in finals too (a copy has
                    // no CDS archive): final, so a reused loader may keep them.
                    f.access |= Opcodes.ACC_FINAL;
                }
            }
        }
        for (MethodNode m : cn.methods) {
            if (cn.name.equals(IMMUTABLES) && m.name.startsWith("listFromTrustedArray")) {
                m.access = (m.access & ~(Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED)) | Opcodes.ACC_PUBLIC;
            }
            for (AbstractInsnNode insn : m.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call
                        && call.owner.equals("jdk/internal/access/SharedSecrets")
                        && call.name.equals("getJavaUtilCollectionAccess")) {
                    m.instructions.set(call, new InsnNode(Opcodes.ACONST_NULL));
                } else if (insn instanceof MethodInsnNode call
                        && call.owner.equals("jdk/internal/access/SharedSecrets")
                        && call.name.equals("setJavaUtilCollectionAccess")) {
                    m.instructions.set(call, new InsnNode(Opcodes.POP)); // It would rewire the host's JDK.
                } else if (insn instanceof MethodInsnNode call
                        && call.owner.equals("jdk/internal/access/JavaUtilCollectionAccess")
                        && Type.getArgumentTypes(call.desc).length == 1) {
                    m.instructions.insertBefore(call, new InsnNode(Opcodes.SWAP));
                    m.instructions.insertBefore(call, new InsnNode(Opcodes.POP));
                    m.instructions.set(
                            call, new MethodInsnNode(Opcodes.INVOKESTATIC, IMMUTABLES, call.name, call.desc, false));
                } else if (insn instanceof FieldInsnNode f
                        && f.getOpcode() == Opcodes.GETSTATIC
                        && f.owner.equals(IMMUTABLES)
                        && (f.name.equals("SALT32L") || f.name.equals("REVERSE"))) {
                    m.instructions.set(
                            f,
                            hook(
                                    SeedsRt.class,
                                    f.name.equals("SALT32L") ? "immutablesSalt" : "immutablesReverse",
                                    "()" + f.desc));
                }
            }
        }
    }

    /** JDK classes whose own hashCode is a value's: a call on one needs no hook. */
    private static final Set<String> VALUE_HASHES = Set.of(
            "java/lang/String",
            "java/lang/Integer",
            "java/lang/Long",
            "java/lang/Short",
            "java/lang/Byte",
            "java/lang/Character",
            "java/lang/Boolean",
            "java/lang/Double",
            "java/lang/Float");

    /**
     * {@code Arrays.hashCode(Object[])}, whose loop over the elements JDK 25 has in a class of its internals, which stays
     * outside: there each element's hash would be the JVM's, and its read unseen. The copy gets the loop, as JDK 21's has it.
     */
    static void elementsHashes(ClassNode cn) {
        String desc = "([Ljava/lang/Object;III)I", name = "elementsHash";
        boolean asked = false;
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode insn : m.instructions) {
                if (insn instanceof MethodInsnNode call
                        && call.owner.equals("jdk/internal/util/ArraysSupport")
                        && call.name.equals("hashCode")
                        && call.desc.equals(desc)) {
                    call.owner = cn.name;
                    call.name = name;
                    call.itf = (cn.access & Opcodes.ACC_INTERFACE) != 0;
                    asked = true;
                }
            }
        }
        if (!asked) {
            return;
        }
        // (all, i, end, h): for (end += i; i < end; i++) h = 31 * h + (all[i] == null ? 0 : all[i].hashCode());
        MethodNode m = new MethodNode(
                Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, name, desc, null, null);
        LabelNode next = new LabelNode(), none = new LabelNode(), done = new LabelNode();
        InsnList code = m.instructions;
        code.add(new VarInsnNode(Opcodes.ILOAD, 1));
        code.add(new VarInsnNode(Opcodes.ILOAD, 2));
        code.add(new InsnNode(Opcodes.IADD));
        code.add(new VarInsnNode(Opcodes.ISTORE, 2));
        code.add(next);
        code.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
        code.add(new VarInsnNode(Opcodes.ILOAD, 1));
        code.add(new VarInsnNode(Opcodes.ILOAD, 2));
        code.add(new JumpInsnNode(Opcodes.IF_ICMPGE, done));
        code.add(new VarInsnNode(Opcodes.ALOAD, 0));
        code.add(new VarInsnNode(Opcodes.ILOAD, 1));
        code.add(new InsnNode(Opcodes.AALOAD));
        code.add(new VarInsnNode(Opcodes.ASTORE, 4));
        code.add(new IntInsnNode(Opcodes.BIPUSH, 31));
        code.add(new VarInsnNode(Opcodes.ILOAD, 3));
        code.add(new InsnNode(Opcodes.IMUL));
        code.add(new VarInsnNode(Opcodes.ISTORE, 3));
        code.add(new VarInsnNode(Opcodes.ALOAD, 4));
        code.add(new JumpInsnNode(Opcodes.IFNULL, none));
        code.add(new VarInsnNode(Opcodes.ILOAD, 3));
        code.add(new VarInsnNode(Opcodes.ALOAD, 4));
        code.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Object", "hashCode", "()I", false));
        code.add(new InsnNode(Opcodes.IADD));
        code.add(new VarInsnNode(Opcodes.ISTORE, 3));
        code.add(none);
        code.add(new FrameNode(Opcodes.F_APPEND, 1, new Object[] {"java/lang/Object"}, 0, null));
        code.add(new IincInsnNode(1, 1));
        code.add(new JumpInsnNode(Opcodes.GOTO, next));
        code.add(done);
        code.add(new FrameNode(Opcodes.F_CHOP, 1, null, 0, null));
        code.add(new VarInsnNode(Opcodes.ILOAD, 3));
        code.add(new InsnNode(Opcodes.IRETURN));
        m.maxStack = 3;
        m.maxLocals = 5;
        cn.methods.add(m);
    }

    /**
     * {@code o.hashCode()}: the sandbox's, for an object whose class hashes by
     * identity (a {@code Class}, a {@code Thread}, an enum constant), whose JVM hash differs in every run. True if
     * the call was replaced.
     */
    boolean hashCall(MethodNode m, MethodInsnNode call) {
        if ((call.getOpcode() == Opcodes.INVOKEVIRTUAL || call.getOpcode() == Opcodes.INVOKEINTERFACE)
                && call.name.equals("hashCode")
                && call.desc.equals("()I")
                && !VALUE_HASHES.contains(call.owner)) {
            m.instructions.set(call, hook(SeedsRt.class, "hashCode", "(Ljava/lang/Object;)I"));
            return true;
        }
        return false;
    }
}

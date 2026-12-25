package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Hooks.hook;
import static nz.rd.determino.internal.sandbox.Hooks.refuse;

import java.util.Map;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * What a program's calls into the JDK would do to the host: files, URLs and the network, system properties and the
 * environment, the clock, JVM-wide statics, SSL and reflection. Each method recognises its calls and rewrites them in
 * place to the sandbox's own runtime (or a refusal), and says whether it did.
 */
final class HostCalls {
    private final RewriteContext ctx;

    HostCalls(RewriteContext ctx) {
        this.ctx = ctx;
    }

    private static final String FILES_RT = "nz/rd/determino/internal/sandbox/FilesRt";

    /** Whether {@code call} is to a method {@code java.io.File} declares, on a File or a class of the program's that is one. */
    private boolean filesOwn(MethodInsnNode call) {
        return call.owner.equals("java/io/File")
                || ClassFacts.isGuest(call.owner)
                        && FILE_METHODS.contains(call.name + call.desc)
                        && ctx.facts.isA(call.owner, "java/io/File")
                        && !ctx.facts.declaresOrInherits(call.owner, call.name + call.desc);
    }

    private static final Set<String> FILE_METHODS = java.util.Arrays.stream(java.io.File.class.getMethods())
            .filter(f -> f.getDeclaringClass() == java.io.File.class)
            .map(f -> f.getName() + Type.getMethodDescriptor(f))
            .collect(java.util.stream.Collectors.toUnmodifiableSet());

    /**
     * A call of {@code java.io.File}'s through a subclass of the program's that doesn't have the method itself, or a
     * subclass's {@code super.exists()}: as one on a File, which the hooks ({@link FilesRt}) are for.
     */
    void throughFileSubclass(MethodNode m, MethodInsnNode call) {
        if (!(ctx.asProgram() || ctx.isLogging())
                || call.getOpcode() != Opcodes.INVOKEVIRTUAL && call.getOpcode() != Opcodes.INVOKESPECIAL
                || JdkRefusals.FILE_PURE.contains(call.name)
                || !filesOwn(call)) {
            return;
        }
        if (call.getOpcode() == Opcodes.INVOKESPECIAL) {
            InsnList plain = new InsnList();
            Operands held = Operands.take(m, Type.getArgumentTypes(call.desc), 0, plain);
            plain.add(
                    new MethodInsnNode(Opcodes.INVOKESTATIC, FILES_RT, "asFile", "(Ljava/io/File;)Ljava/io/File;", false));
            held.back(plain);
            m.instructions.insertBefore(call, plain);
            call.setOpcode(Opcodes.INVOKEVIRTUAL);
        }
        call.owner = "java/io/File";
    }

    /**
     * What is left of the file system once {@link JdkHooks} has sent what the run's disk answers to {@link FilesRt}: what
     * has no counterpart there (the rest of {@code Files} and {@code File}) ends the run by name rather than reach the real
     * one, and constructors that take a file. {@code RandomAccessFile} and {@code FileChannel} are stand-ins.
     */
    boolean fileSystem(MethodNode m, MethodInsnNode call) {
        if (call.name.equals("<init>")
                && (call.owner.equals("java/io/PrintWriter")
                        || call.owner.equals("java/io/PrintStream")
                        || call.owner.equals("java/util/Scanner")
                        || call.owner.equals("java/util/Formatter"))) {
            // The JDK's own code would open a real file: a name, a File or a Path becomes a stream on the disk.
            boolean in = call.owner.equals("java/util/Scanner");
            String arg = call.desc.equals("(Ljava/lang/String;)V")
                    ? "Ljava/lang/String;"
                    : call.desc.equals("(Ljava/io/File;)V")
                            ? "Ljava/io/File;"
                            : call.desc.equals("(Ljava/nio/file/Path;)V") ? "Ljava/nio/file/Path;" : null;
            boolean takesName = !in && arg != null && !arg.equals("Ljava/nio/file/Path;")
                    || in && arg != null && !arg.equals("Ljava/lang/String;");
            if (takesName) {
                String stream = in ? "Ljava/io/InputStream;" : "Ljava/io/OutputStream;";
                m.instructions.insertBefore(
                        call,
                        new MethodInsnNode(
                                Opcodes.INVOKESTATIC,
                                FILES_RT,
                                in ? "openIn" : "openOut",
                                "(" + arg + ")" + stream,
                                false));
                call.desc = "(" + stream + ")V";
                return true;
            }
            if (call.desc.startsWith("(Ljava/lang/String;Ljava/lang/String;")
                    || call.desc.startsWith("(Ljava/io/File;")
                    || in && call.desc.startsWith("(Ljava/nio/file/Path;")
                    || call.desc.startsWith("(Ljava/lang/String;Ljava/nio/charset/Charset;")) {
                refuse(
                        m,
                        call,
                        call.owner.replace('/', '.') + call.desc + " on the host's disk (not modelled; take a stream)");
                return true;
            }
            return false;
        }
        if (call.name.equals("<init>")
                && (call.owner.equals("java/util/zip/ZipFile") || call.owner.equals("java/util/jar/JarFile"))) {
            // Its file, under the other arguments: they wait in fresh locals.
            Type[] args = Type.getArgumentTypes(call.desc);
            InsnList before = new InsnList();
            Operands held = Operands.take(m, args, 1, before);
            before.add(new InsnNode(Opcodes.DUP));
            before.add(new LdcInsnNode(call.owner.replace('/', '.')));
            before.add(new MethodInsnNode(
                    Opcodes.INVOKESTATIC, FILES_RT, "openingJar", "(Ljava/lang/Object;Ljava/lang/String;)V", false));
            held.back(before);
            m.instructions.insertBefore(call, before);
            m.instructions.insert(call, new MethodInsnNode(Opcodes.INVOKESTATIC, FILES_RT, "openedJar", "()V", false));
            return true;
        }
        return false;
    }

    /**
     * A class's methods and constructors in one order, the same in every process (HotSpot's differs from one to the
     * next, and code that walks them would too), without what the sandbox added (its ctx.helpers(), its hashCode). Needs
     * nothing of a run.
     */
    boolean reflectionCall(MethodNode m, MethodInsnNode call) {
        if (call.owner.equals("java/lang/reflect/Field") || call.owner.equals("java/lang/reflect/Member")) {
            return fieldCall(m, call);
        }
        if (call.owner.equals("java/lang/reflect/Array")
                && call.name.startsWith("get")
                && call.desc.startsWith("(Ljava/lang/Object;I)")) {
            // The model is told what it read, once it has: another thread may step as the call is made.
            int array = m.maxLocals, index = array + 1;
            m.maxLocals = index + 1;
            InsnList before = new InsnList();
            before.add(new VarInsnNode(Opcodes.ISTORE, index));
            before.add(new InsnNode(Opcodes.DUP));
            before.add(new VarInsnNode(Opcodes.ASTORE, array));
            before.add(new VarInsnNode(Opcodes.ILOAD, index));
            m.instructions.insertBefore(call, before);
            InsnList after = new InsnList();
            after.add(new VarInsnNode(Opcodes.ALOAD, array));
            after.add(new VarInsnNode(Opcodes.ILOAD, index));
            after.add(hook(HandlesRt.class, "elementRead", "(Ljava/lang/Object;I)V"));
            m.instructions.insert(call, after);
            return false;
        }
        if (call.owner.equals("java/lang/invoke/LambdaMetafactory")
                && (call.name.equals("metafactory") || call.name.equals("altMetafactory"))) {
            // A lambda a library makes itself: its types may be copies, as javac's may (Lambdas.copiesLambdas).
            if (call.name.equals("altMetafactory")) {
                // It reads its arguments from an array: under X86_64 the thread's own stores to it go first.
                m.instructions.insertBefore(call, Crossings.Leaves.ALL.hook());
            }
            m.instructions.set(call, hook(LinkageRt.class, call.name, call.desc));
            return true;
        }
        if (!call.owner.equals("java/lang/Class") || call.getOpcode() != Opcodes.INVOKEVIRTUAL) {
            return false;
        }
        String hook =
                switch (call.name + call.desc) {
                    case "getMethods()[Ljava/lang/reflect/Method;" -> "classGetMethods";
                    case "getDeclaredMethods()[Ljava/lang/reflect/Method;" -> "classGetDeclaredMethods";
                    case "getDeclaredMethod(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;" -> "classGetDeclaredMethod";
                    case "getMethod(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;" -> "classGetMethod";
                    case "getFields()[Ljava/lang/reflect/Field;" -> "classGetFields";
                    case "getDeclaredFields()[Ljava/lang/reflect/Field;" -> "classGetDeclaredFields";
                    case "getField(Ljava/lang/String;)Ljava/lang/reflect/Field;" -> "classGetField";
                    case "getDeclaredField(Ljava/lang/String;)Ljava/lang/reflect/Field;" -> "classGetDeclaredField";
                    case "getConstructors()[Ljava/lang/reflect/Constructor;" -> "classGetConstructors";
                    case "getDeclaredConstructors()[Ljava/lang/reflect/Constructor;" -> "classGetDeclaredConstructors";
                    default -> null;
                };
        if (hook == null) {
            return false;
        }
        if (call.desc.contains("[Ljava/lang/Class;")) {
            // The lookup reads the parameter types from memory: under X86_64 the thread's own stores to them go first.
            m.instructions.insertBefore(call, Crossings.Leaves.ALL.hook());
        }
        m.instructions.set(
                call,
                new MethodInsnNode(
                        Opcodes.INVOKESTATIC,
                        "nz/rd/determino/internal/jdk/Reflection",
                        hook,
                        "(Ljava/lang/Class;" + call.desc.substring(1),
                        false));
        return true;
    }

    /**
     * A static final the rewriter made writable ({@link Program#unfinalled}) is final still to the program's
     * reflection: {@code getModifiers}, {@code accessFlags}, {@code toString} and {@code toGenericString} say so, by
     * their hooks in {@link ClassesRt}, and a {@code set} of one throws as the JDK's does. A {@code set} is checked
     * and then made as written, still the JDK call it was: false, for it.
     */
    private boolean fieldCall(MethodNode m, MethodInsnNode call) {
        if (call.owner.equals("java/lang/reflect/Field") && call.name.startsWith("set") && call.desc.endsWith(")V")) {
            Type[] args = Type.getArgumentTypes(call.desc);
            if (args.length != 2 || !args[0].getDescriptor().equals("Ljava/lang/Object;")) {
                return false; // setAccessible
            }
            // The field under its target and value: both into locals, the field asked about, both back.
            int value = m.maxLocals, target = value + args[1].getSize();
            m.maxLocals = target + 1;
            InsnList code = new InsnList();
            code.add(new VarInsnNode(args[1].getOpcode(Opcodes.ISTORE), value));
            code.add(new VarInsnNode(Opcodes.ASTORE, target));
            code.add(new InsnNode(Opcodes.DUP));
            code.add(new VarInsnNode(args[1].getOpcode(Opcodes.ILOAD), value));
            if (args[1].getSort() != Type.OBJECT) {
                Type boxed = Type.getObjectType(BOXES.get(args[1].getSort()));
                code.add(new MethodInsnNode(
                        Opcodes.INVOKESTATIC,
                        boxed.getInternalName(),
                        "valueOf",
                        "(" + args[1].getDescriptor() + ")" + boxed.getDescriptor(),
                        false));
            }
            code.add(
                    args[1].getSort() == Type.OBJECT
                            ? new InsnNode(Opcodes.ACONST_NULL)
                            : new LdcInsnNode(args[1].getClassName()));
            code.add(hook(
                    ClassesRt.class, "fieldSet", "(Ljava/lang/reflect/Field;Ljava/lang/Object;Ljava/lang/String;)V"));
            code.add(new VarInsnNode(Opcodes.ALOAD, target));
            code.add(new VarInsnNode(args[1].getOpcode(Opcodes.ILOAD), value));
            m.instructions.insertBefore(call, code);
            return false;
        }
        if (call.owner.equals("java/lang/reflect/Field")
                && call.name.startsWith("get")
                && call.desc.startsWith("(Ljava/lang/Object;)")) {
            // A static field's class is initialised by the read, as by the JVM's (Field.get): the field under its
            // target, asked about, the target back. And the model is told what it read.
            int target = m.maxLocals, field = target + 1;
            m.maxLocals = field + 1;
            InsnList code = new InsnList();
            code.add(new VarInsnNode(Opcodes.ASTORE, target));
            code.add(new InsnNode(Opcodes.DUP));
            code.add(new VarInsnNode(Opcodes.ASTORE, field));
            code.add(new InsnNode(Opcodes.DUP));
            code.add(hook(ClassesRt.class, "fieldAccess", "(Ljava/lang/reflect/Field;)V"));
            code.add(new VarInsnNode(Opcodes.ALOAD, target));
            m.instructions.insertBefore(call, code);
            InsnList after = new InsnList();
            after.add(new VarInsnNode(Opcodes.ALOAD, field));
            after.add(new VarInsnNode(Opcodes.ALOAD, target));
            after.add(hook(HandlesRt.class, "fieldRead", "(Ljava/lang/reflect/Field;Ljava/lang/Object;)V"));
            m.instructions.insert(call, after);
            return false;
        }
        String hook =
                switch (call.name + call.desc) {
                    case "getModifiers()I" -> "fieldModifiers";
                    case "accessFlags()Ljava/util/Set;" -> "fieldAccessFlags";
                    case "toString()Ljava/lang/String;" -> "fieldToString";
                    case "toGenericString()Ljava/lang/String;" -> "fieldToGenericString";
                    default -> null;
                };
        if (hook == null) {
            return false;
        }
        m.instructions.set(call, hook(ClassesRt.class, hook, "(Ljava/lang/reflect/Member;" + call.desc.substring(1)));
        return true;
    }

    /** The box of each primitive sort, by {@link Type#getSort}. */
    private static final Map<Integer, String> BOXES = Map.of(
            Type.BOOLEAN, "java/lang/Boolean",
            Type.BYTE, "java/lang/Byte",
            Type.CHAR, "java/lang/Character",
            Type.SHORT, "java/lang/Short",
            Type.INT, "java/lang/Integer",
            Type.FLOAT, "java/lang/Float",
            Type.LONG, "java/lang/Long",
            Type.DOUBLE, "java/lang/Double");

    static final String GLOBALS = "nz/rd/determino/internal/sandbox/JvmGlobals";

    /**
     * URL stream handlers: {@code URL.setURLStreamHandlerFactory} sets the process's factory ({@link JvmGlobals}), never
     * the JVM's (embedded Tomcat's would stay in the host, which would call the run's copy of Tomcat for its own URLs).
     * So the program's URLs are made with the handler the JDK would have asked that factory for: {@code new URL(spec)},
     * {@code new URL(context, spec)}, {@code new URL(protocol, host, [port,] file)}, {@code URL.of(uri, null)} and
     * {@code URI.toURL()}. URLs the JDK's own code makes don't see it.
     */
    boolean urlCall(MethodNode m, MethodInsnNode call) {
        String handler = "Ljava/net/URLStreamHandler;";
        if (call.getOpcode() != Opcodes.INVOKESPECIAL
                || !call.owner.equals("java/net/URL")
                || !call.name.equals("<init>")) {
            return false;
        }
        InsnList code = new InsnList();
        String withContext = "(Ljava/net/URL;Ljava/lang/String;" + handler + ")V";
        switch (call.desc) {
            case "(Ljava/lang/String;)V", "(Ljava/net/URL;Ljava/lang/String;)V" -> {
                if (call.desc.equals("(Ljava/lang/String;)V")) {
                    code.add(new InsnNode(Opcodes.ACONST_NULL));
                    code.add(new InsnNode(Opcodes.SWAP));
                }
                code.add(new InsnNode(Opcodes.DUP2));
                code.add(new MethodInsnNode(
                        Opcodes.INVOKESTATIC,
                        GLOBALS,
                        "urlHandler",
                        "(Ljava/net/URL;Ljava/lang/String;)" + handler,
                        false));
                call.desc = withContext;
            }
            case "(Ljava/lang/String;Ljava/lang/String;ILjava/lang/String;)V",
                    "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V" -> {
                // The protocol is under the rest: they wait in fresh locals while its handler is found.
                boolean port = call.desc.startsWith("(Ljava/lang/String;Ljava/lang/String;I");
                int file = m.maxLocals, host = file + 1, number = file + 2, found = file + 3;
                m.maxLocals += 4;
                code.add(new VarInsnNode(Opcodes.ASTORE, file));
                if (port) {
                    code.add(new VarInsnNode(Opcodes.ISTORE, number));
                }
                code.add(new VarInsnNode(Opcodes.ASTORE, host));
                code.add(new InsnNode(Opcodes.DUP));
                code.add(new MethodInsnNode(
                        Opcodes.INVOKESTATIC, GLOBALS, "urlHandler", "(Ljava/lang/String;)" + handler, false));
                code.add(new VarInsnNode(Opcodes.ASTORE, found));
                code.add(new VarInsnNode(Opcodes.ALOAD, host));
                code.add(port ? new VarInsnNode(Opcodes.ILOAD, number) : new InsnNode(Opcodes.ICONST_M1));
                code.add(new VarInsnNode(Opcodes.ALOAD, file));
                code.add(new VarInsnNode(Opcodes.ALOAD, found));
                call.desc = "(Ljava/lang/String;Ljava/lang/String;ILjava/lang/String;" + handler + ")V";
            }
            default -> {
                return false; // An explicit handler.
            }
        }
        m.instructions.insertBefore(call, code);
        return true;
    }

    private static final Set<String> LOOKUPS = Set.of(
            "getByName",
            "getAllByName",
            "getLocalHost",
            "getLoopbackAddress",
            "getHostName",
            "getCanonicalHostName",
            "isReachable");

    /**
     * A call of one of {@code InetAddress}'s methods that ask the host, through {@code Inet4Address} or
     * {@code Inet6Address} ({@code Inet4Address.getByName(name)}, as Undertow has it), which inherit them: to
     * {@code InetAddress}'s, which is what the rest here looks for.
     */
    static void throughAddressClass(MethodInsnNode call) {
        if ((call.owner.equals("java/net/Inet4Address") || call.owner.equals("java/net/Inet6Address"))
                && call.getOpcode() != Opcodes.INVOKESPECIAL
                && LOOKUPS.contains(call.name)) {
            call.owner = "java/net/InetAddress";
        }
    }

    /**
     * The network: the JDK's own code that would make real connections, where the program reaches it, ends the run
     * by name (the JDK's code isn't rewritten, so its sockets are the host's). Not {@code java.net.http}'s client,
     * which is always inside, as the program's own code is ({@link Program#asProgram}). URLs are judged when opened: network
     * protocols end the run, others (the class path's {@code file:} and {@code jar:}) open as they are. Names are
     * looked up without a resolver.
     */
    boolean realNetwork(MethodNode m, MethodInsnNode call) {
        if (call.owner.equals("javax/net/ssl/SSLContext")
                && call.getOpcode() == Opcodes.INVOKEVIRTUAL
                && (call.name.equals("getSocketFactory") || call.name.equals("getServerSocketFactory"))
                && call.desc.startsWith("()")) {
            // TLS sockets: the sandbox's own, an SSLEngine of this context over each of its connections.
            String factory = Program.SURROGATE + "javax/net/ssl/"
                    + (call.name.equals("getSocketFactory") ? "SSLSocketFactory" : "SSLServerSocketFactory");
            m.instructions.set(
                    call,
                    new MethodInsnNode(
                            Opcodes.INVOKESTATIC,
                            factory,
                            "$determino$of",
                            "(Ljavax/net/ssl/SSLContext;)L" + factory + ";",
                            false));
            return true;
        }
        if (call.owner.equals("jdk/net/Sockets")) {
            // Statics for what the sockets do themselves, by classes the JDK's own code compares with its own.
            String socket = Type.getArgumentTypes(call.desc)[0].getInternalName();
            boolean set = call.name.equals("setOption");
            if (set) {
                m.instructions.insert(call, new InsnNode(Opcodes.POP)); // It returns the socket.
            }
            m.instructions.set(
                    call,
                    new MethodInsnNode(
                            Opcodes.INVOKEVIRTUAL,
                            socket,
                            call.name,
                            set
                                    ? "(Ljava/net/SocketOption;Ljava/lang/Object;)L" + socket + ";"
                                    : "(Ljava/net/SocketOption;)Ljava/lang/Object;",
                            false));
            return true;
        }
        return false;
    }
}

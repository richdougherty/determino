package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Hooks.hook;

import java.util.List;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * {@code java.util.logging}'s copy, which every run has inside: each process its own log manager, loggers, levels
 * and handlers. Where the JDK's code would reach the JDK's internals or the host JVM, the copy calls the sandbox's
 * {@link Jul} instead; and {@code LogRecord} and {@code Logger} are changed before they are rewritten so that a
 * recording ({@link Logs}) gets each record a logger lets through.
 */
final class LoggingCopy {
    private final RewriteContext ctx;

    LoggingCopy(RewriteContext ctx) {
        this.ctx = ctx;
    }

    private static final String JUL = "nz/rd/determino/internal/sandbox/Jul";

    /** Where {@code java.util.logging}'s copy is, as internal names start. */
    static final String LOGGING = Program.SURROGATE + Program.LOGGING;

    /**
     * {@code java.util.logging}'s copy, where the JDK's would reach the JDK's internals or the host JVM ({@link Jul}):
     * it doesn't register as the JDK's {@code System.Logger} backend or take over its bootstrap loggers (the JDK's own
     * code outside keeps the host's); its configuration keys and caller inference see the JDK's class names; the
     * installation's {@code logging.properties} is on the node's disk when it is read.
     */
    boolean specialCase(MethodNode m, MethodInsnNode call) {
        InsnList code = new InsnList();
        switch (call.owner + "." + call.name) {
            case "jdk/internal/access/SharedSecrets.getJavaUtilResourceBundleAccess" -> code.add(
                    new MethodInsnNode(Opcodes.INVOKESTATIC, JUL, "resourceBundleAccess", call.desc, false));
            case "jdk/internal/access/SharedSecrets.getJavaAWTAccess" -> code.add(new InsnNode(Opcodes.ACONST_NULL));
            case "jdk/internal/logger/BootstrapLogger.redirectTemporaryLoggers" -> {}
            case "sun/util/logging/internal/LoggingProviderImpl.setLogManagerAccess" -> code.add(
                    new InsnNode(Opcodes.POP));
            case "jdk/internal/logger/SurrogateLogger.isFilteredFrame" -> code.add(
                    new MethodInsnNode(Opcodes.INVOKESTATIC, JUL, "isFilteredFrame", call.desc, false));
            case "jdk/internal/logger/SurrogateLogger.getSimpleFormat" -> code.add(
                    new MethodInsnNode(Opcodes.INVOKESTATIC, JUL, "simpleFormat", call.desc, false));
            case "java/lang/Class.getName" -> code.add(new MethodInsnNode(
                    Opcodes.INVOKESTATIC, JUL, "className", "(Ljava/lang/Class;)Ljava/lang/String;", false));
            case "java/lang/StackWalker$StackFrame.getClassName" -> code.add(new MethodInsnNode(
                    Opcodes.INVOKESTATIC,
                    JUL,
                    "frameClassName",
                    "(Ljava/lang/StackWalker$StackFrame;)Ljava/lang/String;",
                    false));
            case "java/lang/ClassLoader.loadClass" -> {
                if (!call.desc.equals("(Ljava/lang/String;)Ljava/lang/Class;")) {
                    return false;
                }
                // A class its configuration names ("handlers", "config"): java.util.logging's are the run's copies.
                // (Only
                // here, not in the loader: the JVM, and Proxy, find java.util.logging.Logger by name as the JDK's.)
                code.add(hook(ClassesRt.class, "loadName", "(Ljava/lang/String;)Ljava/lang/String;"));
                code.add(new MethodInsnNode(call.getOpcode(), call.owner, call.name, call.desc, call.itf));
            }
            case LOGGING + "LogManager.getConfigurationFileName" -> {
                code.add(new MethodInsnNode(call.getOpcode(), call.owner, call.name, call.desc, call.itf));
                code.add(new MethodInsnNode(
                        Opcodes.INVOKESTATIC,
                        JUL,
                        "configurationFile",
                        "(Ljava/lang/String;)Ljava/lang/String;",
                        false));
            }
            default -> {
                return false;
            }
        }
        m.instructions.insert(call, code);
        m.instructions.remove(call);
        return true;
    }

    /**
     * What the copy asks of the process as it starts, before other code's rewriting: {@code LogManager}'s shutdown hook, and
     * the system properties, as they were when the start was put off ({@link LoggingStart}).
     */
    boolean starting(MethodNode m, MethodInsnNode call) {
        String to = call.owner + "." + call.name + call.desc;
        MethodInsnNode jul;
        if (to.equals("java/lang/System.getProperty(Ljava/lang/String;)Ljava/lang/String;")) {
            jul = new MethodInsnNode(Opcodes.INVOKESTATIC, JUL, "property", call.desc, false);
        } else if (to.equals("java/lang/Runtime.addShutdownHook(Ljava/lang/Thread;)V")) {
            jul = new MethodInsnNode(
                    Opcodes.INVOKESTATIC, JUL, "addShutdownHook", "(Ljava/lang/Runtime;Ljava/lang/Thread;)V", false);
        } else {
            return false;
        }
        m.instructions.set(call, jul);
        return true;
    }

    /** {@code LogRecord}'s fields that a recording ({@link Logs}) takes, each copied as it is written. */
    private static final List<String> RECORDED = List.of("loggerName", "message", "parameters", "thrown");

    /**
     * Recording {@code java.util.logging}'s records ({@link Logs}), in its copy, before it is rewritten: each write of a
     * field a recording takes is copied to a field of the sandbox's (not a location: no step, and the writer's own
     * value whatever the memory model), and {@code Logger.log(LogRecord)}, once its logger's level and filter let the
     * record through, hands those copies to {@link Logs#record}.
     */
    void recorded(ClassNode cn) {
        if (cn.name.equals(LOGGING + "LogRecord")) {
            for (String f : RECORDED) {
                String desc = cn.fields.stream()
                        .filter(x -> x.name.equals(f))
                        .findFirst()
                        .orElseThrow()
                        .desc;
                cn.fields.add(new FieldNode(
                        Opcodes.ACC_PRIVATE | Opcodes.ACC_TRANSIENT | Opcodes.ACC_SYNTHETIC,
                        "$determino$" + f,
                        desc,
                        null,
                        null));
            }
            for (MethodNode m : cn.methods) {
                for (AbstractInsnNode insn : m.instructions.toArray()) {
                    if (insn instanceof FieldInsnNode f
                            && f.getOpcode() == Opcodes.PUTFIELD
                            && f.owner.equals(cn.name)
                            && RECORDED.contains(f.name)) {
                        InsnList copy = new InsnList();
                        copy.add(new InsnNode(Opcodes.DUP2));
                        copy.add(new FieldInsnNode(Opcodes.PUTFIELD, cn.name, "$determino$" + f.name, f.desc));
                        m.instructions.insertBefore(f, copy);
                    }
                }
            }
            // Added after the rewriting (a helper): its reads of the copies stay the JVM's.
            MethodNode record = new MethodNode(
                    Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC,
                    "$determino$record",
                    "()V",
                    null,
                    null);
            StringBuilder desc = new StringBuilder("(");
            for (String f : RECORDED) {
                String d = cn.fields.stream()
                        .filter(x -> x.name.equals(f))
                        .findFirst()
                        .orElseThrow()
                        .desc;
                record.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
                record.instructions.add(new FieldInsnNode(Opcodes.GETFIELD, cn.name, "$determino$" + f, d));
                desc.append(
                        d.equals("Ljava/lang/String;")
                                        || d.equals("[Ljava/lang/Object;")
                                        || d.equals("Ljava/lang/Throwable;")
                                ? d
                                : "Ljava/lang/Object;");
            }
            record.instructions.add(new MethodInsnNode(
                    Opcodes.INVOKESTATIC, "nz/rd/determino/internal/sandbox/Logs", "record", desc + ")V", false));
            record.instructions.add(new InsnNode(Opcodes.RETURN));
            ctx.helpers().add(record);
        } else if (cn.name.equals(LOGGING + "LogManager")) {
            startsOnce(cn);
        } else if (cn.name.equals(LOGGING + "Logger")) {
            for (MethodNode m : cn.methods) {
                if (!m.name.equals("log") || !m.desc.equals("(L" + LOGGING + "LogRecord;)V")) {
                    continue;
                }
                // After its level and filter checks: where it starts up the loggers' handlers ("Logger logger = this").
                AbstractInsnNode at = m.instructions.getFirst();
                for (AbstractInsnNode insn = at; insn != null; insn = insn.getNext()) {
                    if (insn instanceof VarInsnNode load
                            && load.getOpcode() == Opcodes.ALOAD
                            && load.var == 0
                            && insn.getNext() instanceof VarInsnNode store
                            && store.getOpcode() == Opcodes.ASTORE) {
                        at = insn;
                        break;
                    }
                }
                InsnList hand = new InsnList();
                hand.add(new VarInsnNode(Opcodes.ALOAD, 1));
                hand.add(new MethodInsnNode(
                        Opcodes.INVOKEVIRTUAL, LOGGING + "LogRecord", "$determino$record", "()V", false));
                m.instructions.insertBefore(at, hand);
            }
        }
    }

    private static final String START = "ensureLogManagerInitialized";

    /** {@code LogManager}'s start goes through {@link LoggingStart}: the JDK's method under another name, and one that calls it. */
    private void startsOnce(ClassNode cn) {
        MethodNode start = cn.methods.stream()
                .filter(m -> m.name.equals(START) && m.desc.equals("()V"))
                .findFirst()
                .orElseThrow();
        start.name = "$determino$start";
        // Added after the rewriting (a helper): the run sees none of it.
        MethodNode m = new MethodNode(Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC, START, "()V", null, null);
        LabelNode from = new LabelNode(), to = new LabelNode(), failed = new LabelNode();
        InsnList code = m.instructions;
        code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, JUL, "enter", "()Z", false));
        code.add(new VarInsnNode(Opcodes.ISTORE, 1));
        code.add(from);
        code.add(new VarInsnNode(Opcodes.ALOAD, 0));
        code.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, cn.name, start.name, "()V", false));
        code.add(to);
        code.add(new VarInsnNode(Opcodes.ILOAD, 1));
        code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, JUL, "entered", "(Z)V", false));
        code.add(new InsnNode(Opcodes.RETURN));
        code.add(failed);
        code.add(new FrameNode(
                Opcodes.F_NEW, 2, new Object[] {cn.name, Opcodes.INTEGER}, 1, new Object[] {"java/lang/Throwable"}));
        code.add(new VarInsnNode(Opcodes.ILOAD, 1));
        code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, JUL, "entered", "(Z)V", false));
        code.add(new InsnNode(Opcodes.ATHROW));
        m.tryCatchBlocks.add(new TryCatchBlockNode(from, to, failed, null));
        ctx.helpers().add(m);
    }
}

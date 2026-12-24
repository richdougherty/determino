package nz.rd.determino.internal.host;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;
import java.util.ListIterator;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;

/**
 * Makes the locks java.io's streams take the run's, on a run's threads. The streams (outside, the JDK's own code) lock
 * around each call, a {@code jdk.internal.misc.InternalLock} (a {@code ReentrantLock}, JDK 21) or, when subclassed or given a
 * lock object, a monitor, and hold it while they call the stream under them, which may be the program's and take
 * steps. A second thread of the run that called the same stream then blocked for real, and the run ended
 * {@code LOST_CONTROL}. Now each lock is preceded by the run's monitor on the same object and each unlock followed by
 * its release ({@code Monitors.hostEnter}), so the second thread waits in the schedule, and the real lock is only ever
 * taken by the thread that holds the run's.
 *
 * <p>Only objects a run's thread made count ({@code Monitors.madeByRun}: noted at the end of the constructors of
 * {@code InternalLock} and of java.io's four base classes); the host's own streams are left alone. A lock object of
 * another class handed to a {@code Writer} or {@code Reader} ({@code new Writer(lock)}) isn't seen. Nor are java.io's
 * {@code synchronized} methods ({@code ByteArrayInputStream.transferTo}, the piped streams, whose monitors are waited
 * on): see {@code SharedStreamsTest}. Those of the streams here (JDK 25's {@code BufferedInputStream}) are the run's
 * where the program calls them ({@code JdkMonitors}), as a retransformed class can't drop a method's
 * {@code synchronized}.
 */
public final class IoLocks implements ClassFileTransformer {
    private static final String BRIDGE = "nz/rd/determino/internal/hostbridge/HostBridge";
    private static final String INTERNAL_LOCK = "jdk/internal/misc/InternalLock";

    /** Whose constructors note what they made. */
    private static final Set<String> MADE =
            Set.of(INTERNAL_LOCK, "java/io/InputStream", "java/io/OutputStream", "java/io/Reader", "java/io/Writer");

    /** Whose {@code monitorenter}s on a lock (the stream itself, or its {@code lock}) take the run's monitor too. */
    private static final Set<String> MONITORS = Set.of(
            "java/io/Writer",
            "java/io/Reader",
            "java/io/BufferedWriter",
            "java/io/BufferedReader",
            "java/io/LineNumberReader",
            "java/io/BufferedInputStream",
            "java/io/BufferedOutputStream",
            "java/io/PrintStream",
            "java/io/PrintWriter",
            "java/io/PushbackInputStream",
            "java/io/PushbackReader",
            "java/io/CharArrayWriter",
            "java/io/CharArrayReader",
            "java/io/StringReader",
            "java/io/InputStreamReader",
            "java/io/OutputStreamWriter",
            "sun/nio/cs/StreamEncoder",
            "sun/nio/cs/StreamDecoder");

    /**
     * Whether the agent makes a class's {@code monitorenter}s the run's (internal name): not its synchronized methods,
     * which {@code JdkMonitors} covers where a program calls them.
     */
    public static boolean locks(String className) {
        return MONITORS.contains(className);
    }

    static boolean wanted(String className) {
        return className != null && (MADE.contains(className) || MONITORS.contains(className));
    }

    /** Adds this to the agent, and rewrites the classes already loaded (all of them, normally). */
    static void install(Instrumentation inst) throws Exception {
        IoLocks t = new IoLocks();
        inst.addTransformer(t, true);
        List<Class<?>> loaded = new ArrayList<>();
        for (Class<?> c : inst.getAllLoadedClasses()) {
            if (wanted(c.getName().replace('.', '/')) && inst.isModifiableClass(c)) {
                loaded.add(c);
            }
        }
        if (!loaded.isEmpty()) {
            inst.retransformClasses(loaded.toArray(new Class<?>[0]));
        }
    }

    @Override
    public byte[] transform(
            Module module,
            ClassLoader loader,
            String className,
            Class<?> redefined,
            ProtectionDomain domain,
            byte[] bytes) {
        if (loader != null || !wanted(className)) {
            return null;
        }
        try {
            return rewrite(className, bytes);
        } catch (Throwable t) {
            System.err.println("determino: host agent could not rewrite " + className + ": " + t);
            return null;
        }
    }

    static byte[] rewrite(String className, byte[] bytes) {
        boolean made = MADE.contains(className);
        boolean monitors = MONITORS.contains(className);
        boolean internalLock = className.equals(INTERNAL_LOCK);
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        boolean[] changed = new boolean[1];
        reader.accept(
                new ClassVisitor(Opcodes.ASM9, writer) {
                    @Override
                    public MethodVisitor visitMethod(
                            int access, String name, String desc, String sig, String[] exceptions) {
                        MethodVisitor out = super.visitMethod(access, name, desc, sig, exceptions);
                        MethodVisitor mv = monitors ? unlockingOutsideItsHandler(access, name, desc, out) : out;
                        boolean constructor = made && name.equals("<init>");
                        boolean lock = internalLock && name.equals("lock") && desc.equals("()V");
                        boolean unlock = internalLock && name.equals("unlock") && desc.equals("()V");
                        if (!constructor && !lock && !unlock && !monitors) {
                            return mv;
                        }
                        return new MethodVisitor(Opcodes.ASM9, mv) {
                            @Override
                            public void visitCode() {
                                super.visitCode();
                                if (lock) {
                                    changed[0] = true;
                                    bridge("ioLock");
                                }
                            }

                            @Override
                            public void visitInsn(int op) {
                                if (op == Opcodes.RETURN && (constructor || unlock)) {
                                    changed[0] = true;
                                    bridge(constructor ? "ioMade" : "ioUnlock");
                                    super.visitInsn(op);
                                } else if (monitors && op == Opcodes.MONITORENTER) {
                                    // The run's monitor first, then the real one.
                                    changed[0] = true;
                                    super.visitInsn(Opcodes.DUP);
                                    call("ioLock");
                                    super.visitInsn(op);
                                } else if (monitors && op == Opcodes.MONITOREXIT) {
                                    // The real one first, then the run's.
                                    changed[0] = true;
                                    super.visitInsn(Opcodes.DUP);
                                    super.visitInsn(op);
                                    call("ioUnlock");
                                } else {
                                    super.visitInsn(op);
                                }
                            }

                            private void bridge(String method) {
                                super.visitVarInsn(Opcodes.ALOAD, 0);
                                call(method);
                            }

                            private void call(String method) {
                                super.visitMethodInsn(
                                        Opcodes.INVOKESTATIC, BRIDGE, method, "(Ljava/lang/Object;)V", false);
                            }
                        };
                    }
                },
                0);
        return changed[0] ? writer.toByteArray() : null;
    }

    /**
     * Passes a method on to {@code out} with each run's unlock that follows a {@code monitorexit} taken out of the range of
     * that monitor's own handler, javac's for the end of a synchronized block. The handler covers itself: were the
     * unlock, a step, to throw there (the run is over, the node dies), it would let go of the monitor again, throw as the
     * thread no longer has it, catch that, and so on for ever.
     */
    private static MethodVisitor unlockingOutsideItsHandler(int access, String name, String desc, MethodVisitor out) {
        return new MethodNode(Opcodes.ASM9, access, name, desc, null, null) {
            @Override
            public void visitEnd() {
                for (AbstractInsnNode i : instructions.toArray()) {
                    if (i instanceof MethodInsnNode call && call.owner.equals(BRIDGE) && call.name.equals("ioUnlock")) {
                        leaveOut(this, call);
                    }
                }
                accept(out);
            }
        };
    }

    /** Takes {@code call} out of the innermost handler round it that covers itself. */
    private static void leaveOut(MethodNode m, AbstractInsnNode call) {
        LabelNode own = null;
        for (TryCatchBlockNode t : m.tryCatchBlocks) { // The innermost first.
            if (own == null
                    && t.type == null
                    && covers(m, t, call)
                    && m.tryCatchBlocks.stream()
                            .anyMatch(u -> u.handler == t.handler && covers(m, u, t.handler.getNext()))) {
                own = t.handler;
            }
        }
        if (own == null) {
            return;
        }
        LabelNode before = new LabelNode();
        LabelNode after = new LabelNode();
        m.instructions.insertBefore(call, before);
        m.instructions.insert(call, after);
        for (ListIterator<TryCatchBlockNode> i = m.tryCatchBlocks.listIterator(); i.hasNext(); ) {
            TryCatchBlockNode t = i.next();
            if (t.handler == own && covers(m, t, call)) {
                LabelNode end = t.end;
                t.end = before;
                if (m.instructions.indexOf(end) > m.instructions.indexOf(after) && codeBetween(after, end)) {
                    i.add(new TryCatchBlockNode(after, end, own, t.type));
                }
            }
        }
    }

    private static boolean covers(MethodNode m, TryCatchBlockNode t, AbstractInsnNode i) {
        int at = m.instructions.indexOf(i);
        return m.instructions.indexOf(t.start) <= at && at < m.instructions.indexOf(t.end);
    }

    /** Whether there is an instruction between two labels: an empty range isn't allowed. */
    private static boolean codeBetween(LabelNode from, LabelNode to) {
        for (AbstractInsnNode i = from; i != to; i = i.getNext()) {
            if (i.getOpcode() >= 0) {
                return true;
            }
        }
        return false;
    }
}

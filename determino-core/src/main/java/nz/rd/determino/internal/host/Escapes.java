package nz.rd.determino.internal.host;

import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import nz.rd.determino.internal.hostbridge.EscapeMarks;
import nz.rd.determino.internal.jdk.JdkClasses;
import nz.rd.determino.internal.sandbox.Program;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.GeneratorAdapter;

/**
 * The escape detector, a test mode of the host agent, off unless {@code -Ddetermino.internal.escapes=<file>}: which of the
 * host's own JDK classes (not a run's copies, not the program's) a run's thread entered while it was running the
 * program's code. At exit it writes them to the file, sorted, one per line with its kind ({@link #kind}), after a
 * summary line. Report only: it changes nothing a run does.
 *
 * <p>Once per JVM, every JDK class (a named module of the boot layer) is instrumented: each method starts with
 * {@code if (EscapeMarks.on) EscapeMarks.mark(classId)}. Every method of determino's classes and of the program's
 * (whatever a run's loader defines, the run's copies of JDK classes included) brackets its body with {@code
 * EscapeMarks.enter(side)} and {@code exit}, and a catch block resumes its own side; the engine's thread body registers
 * the host thread as a run's ({@code begin}, {@code end}). So a mark knows whose code the innermost frame outside the
 * JDK is: the program's, or the sandbox's working on its behalf (the hooks, the machine, the engine, the host bridge),
 * which is not reported. An exception that a JDK frame catches can leave the thrower's side in place until the JDK code
 * returns: such hits may be put on the wrong side.
 */
public final class Escapes implements ClassFileTransformer {
    static final String MARKS = "nz/rd/determino/internal/hostbridge/EscapeMarks";
    /** The engine class whose {@code main()} runs a run's thread on its carrier: where the program's side begins. */
    static final String ENGINE_THREAD = "nz/rd/determino/internal/engine/ProgramThread";

    private static final int JDK = 3;

    /** The file {@code -Ddetermino.internal.escapes} names, or null: the detector is off. */
    static String file() {
        return nz.rd.determino.internal.engine.SystemProperties.text(
                nz.rd.determino.internal.engine.SystemProperties.INTERNAL_ESCAPES);
    }

    private final Class<?> marks;
    private final Map<String, Integer> ids = new HashMap<>();
    private final List<String> names = new ArrayList<>();

    private Escapes(Class<?> marks) {
        this.marks = marks;
    }

    /** Instruments this JVM, and writes the report to {@code file} at exit. */
    static void install(Instrumentation inst, Class<?> marks, Path file) throws Exception {
        Escapes e = new Escapes(marks);
        for (Module m : ModuleLayer.boot().modules()) {
            if (!m.canRead(marks.getModule())) {
                inst.redefineModule(m, Set.of(marks.getModule()), Map.of(), Map.of(), Set.of(), Map.of());
            }
        }
        // Load and link what rewriting uses before the transformer is live.
        e.rewrite(classBytes(Object.class), JDK, "java/lang/Object");
        e.rewrite(classBytes(Escapes.class), EscapeMarks.RUNTIME, "");
        inst.addTransformer(e, true);
        List<Class<?>> loaded = new ArrayList<>();
        for (Class<?> c : inst.getAllLoadedClasses()) {
            if (!c.isArray()
                    && !c.isPrimitive()
                    && !c.isHidden()
                    && inst.isModifiableClass(c)
                    && side(c.getModule(), c.getClassLoader(), c.getName().replace('.', '/')) != 0) {
                loaded.add(c);
            }
        }
        for (int i = 0; i < loaded.size(); i += 200) {
            List<Class<?>> batch = loaded.subList(i, Math.min(loaded.size(), i + 200));
            try {
                inst.retransformClasses(batch.toArray(new Class<?>[0]));
            } catch (Throwable t) {
                for (Class<?> c : batch) {
                    try {
                        inst.retransformClasses(c);
                    } catch (Throwable t2) {
                        System.err.println(
                                "determino: escape detector could not instrument " + c.getName() + ": " + t2);
                    }
                }
            }
        }
        marks.getField("on").setBoolean(null, true);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> e.write(file), "determino escapes"));
    }

    /** What a class is to the detector: {@link #JDK}, a side ({@link EscapeMarks}), or 0 (left alone). */
    private static int side(Module module, ClassLoader loader, String name) {
        if (name == null) {
            return 0;
        }
        if (Program.runsLoader(loader) != null) {
            return EscapeMarks.PROGRAM;
        }
        if (name.startsWith("nz/rd/determino/")) {
            return name.equals(MARKS) || name.startsWith("nz/rd/determino/internal/asm/") ? 0 : EscapeMarks.RUNTIME;
        }
        boolean jdk = module != null
                && module.isNamed()
                && module.getLayer() == ModuleLayer.boot()
                && !module.getName().equals("java.instrument"); // the agents' own dispatch, before any transformer
        return jdk ? JDK : 0;
    }

    @Override
    public byte[] transform(
            Module module,
            ClassLoader loader,
            String className,
            Class<?> redefined,
            ProtectionDomain pd,
            byte[] bytes) {
        int side = side(module, loader, className);
        if (side == 0) {
            return null;
        }
        try {
            return rewrite(bytes, side, className);
        } catch (Throwable t) {
            System.err.println("determino: escape detector could not instrument " + className + ": " + t);
            return null;
        }
    }

    private synchronized int id(String className) {
        Integer id = ids.get(className);
        if (id == null) {
            id = names.size() < EscapeMarks.CLASSES ? names.size() : -1;
            if (id >= 0) {
                names.add(className);
            }
            ids.put(className, id);
        }
        return id;
    }

    private byte[] rewrite(byte[] bytes, int side, String className) {
        ClassReader reader = new ClassReader(bytes);
        if (side == JDK) {
            int id = id(className);
            if (id < 0) {
                return null;
            }
            ClassWriter writer = new ClassWriter(reader, 0);
            reader.accept(new Marking(writer, id), 0);
            return writer.toByteArray();
        }
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        boolean threadBody = className.equals(ENGINE_THREAD);
        reader.accept(
                new ClassVisitor(Opcodes.ASM9, writer) {
                    @Override
                    public MethodVisitor visitMethod(int acc, String name, String desc, String sig, String[] ex) {
                        MethodVisitor mv = super.visitMethod(acc, name, desc, sig, ex);
                        boolean begins = threadBody && name.equals("main") && desc.equals("()V");
                        return new Bracketing(mv, acc, name, desc, side, begins);
                    }
                },
                ClassReader.EXPAND_FRAMES);
        return writer.toByteArray();
    }

    /** A JDK class: each method's first act is to mark the class. */
    private static final class Marking extends ClassVisitor {
        private final int id;
        private int version;

        Marking(ClassVisitor cv, int id) {
            super(Opcodes.ASM9, cv);
            this.id = id;
        }

        @Override
        public void visit(int v, int acc, String name, String sig, String sup, String[] itf) {
            version = v & 0xFFFF;
            super.visit(v, acc, name, sig, sup, itf);
        }

        @Override
        public MethodVisitor visitMethod(int acc, String name, String desc, String sig, String[] ex) {
            MethodVisitor mv = super.visitMethod(acc, name, desc, sig, ex);
            return new MethodVisitor(Opcodes.ASM9, mv) {
                @Override
                public void visitCode() {
                    super.visitCode();
                    Label skip = new Label();
                    super.visitFieldInsn(Opcodes.GETSTATIC, MARKS, "on", "Z");
                    super.visitJumpInsn(Opcodes.IFEQ, skip);
                    super.visitLdcInsn(id);
                    super.visitMethodInsn(Opcodes.INVOKESTATIC, MARKS, "mark", "(I)V", false);
                    super.visitLabel(skip);
                    if (version >= Opcodes.V1_6) {
                        super.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
                    }
                    super.visitInsn(Opcodes.NOP); // so that a frame the code starts with isn't at the same offset
                }

                @Override
                public void visitMaxs(int maxStack, int maxLocals) {
                    super.visitMaxs(Math.max(maxStack, 1), maxLocals);
                }
            };
        }
    }

    /**
     * A method of determino's or of the program's: its side while it runs, its caller's after. In a constructor too
     * from its first instruction (a static call before {@code super()} is allowed), and in a catch block its side
     * again: anywhere in the method, its side is right.
     */
    private static final class Bracketing extends GeneratorAdapter {
        private final int side;
        private final boolean begins;
        private final Set<Label> handlers = new HashSet<>();
        private int token;
        private boolean inHandler;

        Bracketing(MethodVisitor mv, int access, String name, String desc, int side, boolean begins) {
            super(Opcodes.ASM9, mv, access, name, desc);
            this.side = side;
            this.begins = begins;
        }

        @Override
        public void visitCode() {
            super.visitCode();
            if (begins) {
                visitMethodInsn(Opcodes.INVOKESTATIC, MARKS, "begin", "()I", false);
            } else {
                push(side);
                visitMethodInsn(Opcodes.INVOKESTATIC, MARKS, "enter", "(I)I", false);
            }
            token = newLocal(Type.INT_TYPE);
            storeLocal(token);
        }

        @Override
        public void visitInsn(int opcode) {
            if (opcode >= Opcodes.IRETURN && opcode <= Opcodes.RETURN || opcode == Opcodes.ATHROW) {
                loadLocal(token);
                visitMethodInsn(Opcodes.INVOKESTATIC, MARKS, begins ? "end" : "exit", "(I)V", false);
            }
            super.visitInsn(opcode);
        }

        @Override
        public void visitTryCatchBlock(Label start, Label end, Label handler, String type) {
            handlers.add(handler);
            super.visitTryCatchBlock(start, end, handler, type);
        }

        @Override
        public void visitLabel(Label label) {
            super.visitLabel(label);
            inHandler |= handlers.contains(label);
        }

        @Override
        public void visitFrame(int type, int nLocal, Object[] local, int nStack, Object[] stack) {
            super.visitFrame(type, nLocal, local, nStack, stack);
            if (inHandler) { // after the handler's frame, before its first instruction
                inHandler = false;
                push(side);
                visitMethodInsn(Opcodes.INVOKESTATIC, MARKS, "resume", "(I)V", false);
            }
        }
    }

    /**
     * A JDK class's first classification. {@code kernel}: the host's class is in the kernel ({@link
     * JdkClasses#inKernel}). {@code reviewed}: the 2026-12 JDK table says what a call into it is ({@link
     * nz.rd.determino.internal.sandbox.JdkTable#reviewed}), or it is named, with its enclosing class, in the call-site
     * rewriting of HostCalls or JdkCalls. {@code unreviewed}: neither.
     */
    static String kind(String className) {
        if (JdkClasses.inKernel(className)) {
            return "kernel";
        }
        String internal = className.replace('.', '/');
        if (nz.rd.determino.internal.sandbox.JdkTable.E2026_12_TABLE.reviewed(internal)) {
            return "reviewed";
        }
        for (String named = internal; ; named = named.substring(0, named.lastIndexOf('$'))) {
            if (NAMED.contains(named)) {
                return "reviewed";
            }
            if (named.indexOf('$') < 0) {
                return "unreviewed";
            }
        }
    }

    private static final Pattern CLASS_NAME =
            Pattern.compile("((?:java|javax|jdk|sun|com/sun)/[\\w/$]*[\\w$])(?:\\.|$)");

    /**
     * The JDK classes with a hook ({@link nz.rd.determino.internal.sandbox.JdkHooks}), and those named in HostCalls' and
     * JdkCalls' constants, alone or before a member ({@code
     * java/util/TimeZone.getDefault()...}); package prefixes ({@code java/time/}) left out.
     */
    private static final Set<String> NAMED = named();

    private static Set<String> named() {
        Set<String> out = new HashSet<>(nz.rd.determino.internal.sandbox.JdkHooks.classes());
        for (String c : List.of("HostCalls", "JdkCalls")) {
            try {
                new ClassReader(classBytes("nz/rd/determino/internal/sandbox/" + c))
                        .accept(
                                new ClassVisitor(Opcodes.ASM9) {
                                    @Override
                                    public MethodVisitor visitMethod(
                                            int acc, String name, String desc, String sig, String[] ex) {
                                        return new MethodVisitor(Opcodes.ASM9) {
                                            @Override
                                            public void visitLdcInsn(Object value) {
                                                Matcher m = value instanceof String s ? CLASS_NAME.matcher(s) : null;
                                                if (m != null && m.lookingAt()) {
                                                    out.add(m.group(1));
                                                }
                                            }
                                        };
                                    }
                                },
                                ClassReader.SKIP_DEBUG);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
        return out;
    }

    /** The JDK classes entered on a run's thread from the program's code: name, tab, kind; sorted. */
    List<String> report() throws ReflectiveOperationException {
        boolean[] program = (boolean[]) marks.getField("program").get(null);
        Map<String, String> found = new TreeMap<>();
        List<String> all;
        synchronized (this) {
            all = new ArrayList<>(names);
        }
        for (int id = 0; id < all.size(); id++) {
            if (program[id]) {
                String name = all.get(id).replace('/', '.');
                found.put(name, kind(name));
            }
        }
        Map<String, Integer> counts = new TreeMap<>(Map.of("kernel", 0, "reviewed", 0, "unreviewed", 0));
        found.values().forEach(k -> counts.merge(k, 1, Integer::sum));
        List<String> lines = new ArrayList<>();
        lines.add("# " + counts.toString().replaceAll("[{}]", ""));
        found.forEach((name, kind) -> lines.add(name + "\t" + kind));
        return lines;
    }

    private void write(Path file) {
        try {
            marks.getField("on").setBoolean(null, false);
            Files.write(file, report());
        } catch (Exception e) {
            System.err.println("determino: escape detector could not write " + file + ": " + e);
        }
    }

    private static byte[] classBytes(Class<?> c) throws IOException {
        return classBytes(c.getName().replace('.', '/'));
    }

    private static byte[] classBytes(String internalName) throws IOException {
        try (InputStream in = Escapes.class.getClassLoader().getResourceAsStream(internalName + ".class")) {
            if (in == null) {
                throw new IOException("no " + internalName);
            }
            return in.readAllBytes();
        }
    }
}

package nz.rd.determino.internal.host;

import java.lang.instrument.ClassFileTransformer;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.security.ProtectionDomain;
import java.util.HashSet;
import java.util.Set;
import nz.rd.determino.internal.engine.SystemProperties;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * A run's paths are POSIX's on a host whose aren't (Windows): the agent's rewriting of the JDK's path code, installed
 * there only. A run is a POSIX machine ({@code file.separator} "/", {@code user.dir} /home/guest), and on Linux and
 * macOS {@code java.io.File} is the JDK's {@code UnixFileSystem} already. On Windows it is {@code WinNTFileSystem}:
 * {@code /tmp/x} became {@code \tmp\x}, not absolute (no drive), equal to {@code /TMP/X}. Here, on a run's thread
 * ({@code HostBridge.posix()}):
 * <ul>
 *   <li>{@code WinNTFileSystem}'s path methods (normalize, resolve, isAbsolute, compare, hashCode...) answer as
 *       {@code UnixFileSystem}'s do ({@code HostBridge.posix_*});</li>
 *   <li>{@code java.io.File}'s own reads of {@code separatorChar}, {@code separator}, {@code pathSeparatorChar} and
 *       {@code pathSeparator} are '/' and ':' (its {@code getName}, {@code getParent}, {@code toURI} use them);</li>
 *   <li>{@code FileSystems.getDefault()} is the run's POSIX file system ({@code RunFileSystem}), so {@code Path.of},
 *       {@code Paths.get} and {@code File.toPath} make POSIX paths.</li>
 * </ul>
 * Off a run's thread each answers as the JDK does, so determino's own host-side code sees Windows' paths. On one,
 * a host path ({@code C:\...}, {@code \\host\share}, any backslash: {@code HostBridge.hostPath}) keeps Windows'
 * rules too: the JDK's class loaders work on the class path's files on a run's thread.
 */
final class PosixPaths implements ClassFileTransformer {
    private static final String BRIDGE = "nz/rd/determino/internal/hostbridge/HostBridge";
    static final String WINNT = "java/io/WinNTFileSystem";
    static final String FILE = "java/io/File";
    static final String FILE_SYSTEMS = "java/nio/file/FileSystems";
    static final String PATH = "java/nio/file/Path";

    /** Whether this host's java.io.File isn't POSIX's: the only place this is installed. */
    static boolean needed() {
        return java.io.File.separatorChar != '/'
                || SystemProperties.flag(SystemProperties.INTERNAL_WINDOWS_PATHS, false);
    }

    static boolean wanted(String className) {
        return WINNT.equals(className)
                || FILE.equals(className)
                || FILE_SYSTEMS.equals(className)
                || PATH.equals(className);
    }

    /** name + descriptor (less the receiver) of each HostBridge.posix_ method: the WinNTFileSystem methods to wrap. */
    private final Set<String> bridged = new HashSet<>();

    PosixPaths(Class<?> bridge) {
        for (Method m : bridge.getMethods()) {
            if (Modifier.isStatic(m.getModifiers()) && m.getName().startsWith("posix_")) {
                bridged.add(m.getName().substring("posix_".length()) + Type.getMethodDescriptor(m));
            }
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
        if (!wanted(className)) {
            return null;
        }
        try {
            ClassReader reader = new ClassReader(bytes);
            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            boolean[] changed = new boolean[1];
            reader.accept(
                    new ClassVisitor(Opcodes.ASM9, writer) {
                        @Override
                        public MethodVisitor visitMethod(
                                int access, String name, String desc, String sig, String[] exceptions) {
                            MethodVisitor mv = super.visitMethod(access, name, desc, sig, exceptions);
                            boolean instance =
                                    (access & (Opcodes.ACC_STATIC | Opcodes.ACC_NATIVE | Opcodes.ACC_ABSTRACT)) == 0;
                            if (className.equals(WINNT) && instance && bridged.contains(name + desc)) {
                                changed[0] = true;
                                return delegating(mv, name, desc);
                            }
                            if (className.equals(FILE_SYSTEMS)
                                    && name.equals("getDefault")
                                    && desc.equals("()Ljava/nio/file/FileSystem;")) {
                                changed[0] = true;
                                return runFileSystemFirst(mv);
                            }
                            if (className.equals(PATH) && name.equals("toFile") && desc.equals("()Ljava/io/File;")) {
                                // Its "is this path the default file system's": a host path's own, on a run's thread.
                                return new MethodVisitor(Opcodes.ASM9, mv) {
                                    @Override
                                    public void visitMethodInsn(int op, String owner, String n, String d, boolean itf) {
                                        super.visitMethodInsn(op, owner, n, d, itf);
                                        if (owner.equals(FILE_SYSTEMS) && n.equals("getDefault")) {
                                            changed[0] = true;
                                            super.visitVarInsn(Opcodes.ALOAD, 0);
                                            super.visitMethodInsn(
                                                    Opcodes.INVOKESTATIC,
                                                    BRIDGE,
                                                    "defaultFor",
                                                    "(Ljava/nio/file/FileSystem;Ljava/lang/Object;)Ljava/nio/file/FileSystem;",
                                                    false);
                                        }
                                    }
                                };
                            }
                            if (className.equals(FILE) && !name.equals("<clinit>")) {
                                // The path the method is about: its File's, the URI or String it is given.
                                Type[] params = Type.getArgumentTypes(desc);
                                boolean firstIsObject = params.length > 0 && params[0].getSort() == Type.OBJECT;
                                int subject = (access & Opcodes.ACC_STATIC) != 0
                                        ? (firstIsObject ? 0 : -1)
                                        : name.equals("<init>") ? (firstIsObject ? 1 : -1) : 0;
                                return new MethodVisitor(Opcodes.ASM9, mv) {
                                    @Override
                                    public void visitFieldInsn(int opcode, String owner, String field, String fdesc) {
                                        super.visitFieldInsn(opcode, owner, field, fdesc);
                                        String bridgeMethod = opcode == Opcodes.GETSTATIC && owner.equals(FILE)
                                                ? separatorReader(field, fdesc)
                                                : null;
                                        if (bridgeMethod != null) {
                                            // Straight-line: the value read goes through the bridge, no branch here.
                                            changed[0] = true;
                                            if (subject < 0) {
                                                super.visitInsn(Opcodes.ACONST_NULL);
                                            } else {
                                                super.visitVarInsn(Opcodes.ALOAD, subject);
                                            }
                                            super.visitMethodInsn(
                                                    Opcodes.INVOKESTATIC,
                                                    BRIDGE,
                                                    bridgeMethod,
                                                    "(" + fdesc + "Ljava/lang/Object;)" + fdesc,
                                                    false);
                                        }
                                    }
                                };
                            }
                            return mv;
                        }
                    },
                    // Expanded: the frames this adds are F_NEW, and a method's frames can't be both kinds.
                    ClassReader.EXPAND_FRAMES);
            return changed[0] ? writer.toByteArray() : null;
        } catch (RuntimeException | LinkageError e) {
            System.err.println("determino: host agent could not make " + className + "'s paths POSIX's: " + e);
            return null;
        }
    }

    /** HostBridge's reader for one of java.io.File's separator fields, or null. */
    static String separatorReader(String field, String desc) {
        return switch (field + desc) {
            case "separatorCharC" -> "fileSeparatorChar";
            case "separatorLjava/lang/String;" -> "fileSeparator";
            case "pathSeparatorCharC" -> "filePathSeparatorChar";
            case "pathSeparatorLjava/lang/String;" -> "filePathSeparator";
            default -> null;
        };
    }

    /**
     * {@code if (HostBridge.posix()) return HostBridge.posix_NAME(args);} then the method as it was. The branch target
     * is the method's start state: its receiver and arguments, an empty stack.
     */
    private static MethodVisitor delegating(MethodVisitor mv, String name, String desc) {
        return new MethodVisitor(Opcodes.ASM9, mv) {
            @Override
            public void visitCode() {
                super.visitCode();
                Label body = new Label();
                Type[] args = Type.getArgumentTypes(desc);
                // By the first path or File it is given: a host path keeps WinNTFileSystem's rules.
                if (args.length > 0 && args[0].getSort() == Type.OBJECT) {
                    super.visitVarInsn(Opcodes.ALOAD, 1);
                    super.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "posixFor", "(Ljava/lang/Object;)Z", false);
                } else {
                    super.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "posix", "()Z", false);
                }
                super.visitJumpInsn(Opcodes.IFEQ, body);
                int slot = 1;
                for (Type a : args) {
                    super.visitVarInsn(a.getOpcode(Opcodes.ILOAD), slot);
                    slot += a.getSize();
                }
                super.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "posix_" + name, desc, false);
                super.visitInsn(Type.getReturnType(desc).getOpcode(Opcodes.IRETURN));
                super.visitLabel(body);
                Object[] locals = new Object[args.length + 1];
                locals[0] = WINNT;
                for (int i = 0; i < args.length; i++) {
                    locals[i + 1] = frameType(args[i]);
                }
                super.visitFrame(Opcodes.F_NEW, locals.length, locals, 0, new Object[0]);
            }
        };
    }

    /** {@code FileSystem fs = HostBridge.runDefaultFileSystem(); if (fs != null) return fs;} then the JDK's. */
    private static MethodVisitor runFileSystemFirst(MethodVisitor mv) {
        return new MethodVisitor(Opcodes.ASM9, mv) {
            @Override
            public void visitCode() {
                super.visitCode();
                Label body = new Label();
                super.visitMethodInsn(
                        Opcodes.INVOKESTATIC, BRIDGE, "runDefaultFileSystem", "()Ljava/nio/file/FileSystem;", false);
                super.visitInsn(Opcodes.DUP);
                super.visitJumpInsn(Opcodes.IFNULL, body);
                super.visitInsn(Opcodes.ARETURN);
                super.visitLabel(body);
                super.visitFrame(Opcodes.F_NEW, 0, new Object[0], 1, new Object[] {"java/nio/file/FileSystem"});
                super.visitInsn(Opcodes.POP);
            }
        };
    }

    private static Object frameType(Type t) {
        return switch (t.getSort()) {
            case Type.BOOLEAN, Type.BYTE, Type.CHAR, Type.SHORT, Type.INT -> Opcodes.INTEGER;
            case Type.LONG -> Opcodes.LONG;
            case Type.FLOAT -> Opcodes.FLOAT;
            case Type.DOUBLE -> Opcodes.DOUBLE;
            default -> t.getInternalName();
        };
    }
}

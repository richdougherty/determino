package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.ClassFacts.isGuest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.Map;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.CodeSizeEvaluator;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Which calls HotSpot wouldn't inline, and so can't move reads and writes across.
 */
final class Inlining {
    private final Program program;

    Inlining(RewriteContext ctx) {
        this.program = ctx.program;
    }

    /** The largest method, in bytes of bytecode, C2 inlines at a hot call ({@code -XX:FreqInlineSize}'s default on x86_64 and AArch64). */
    static final int FREQ_INLINE_SIZE = 325;

    final Map<String, Boolean> notInlined = new HashMap<>();

    /**
     * Whether C2 makes this call to the program's code rather than inlining it: the method it reaches (as declared,
     * or inherited) is native, or larger than {@link #FREQ_INLINE_SIZE}, or the call is the method calling itself (C2
     * inlines a recursion one level deep, {@code MaxRecursiveInlineLevel}; here every recursive call is made). A call
     * through an interface or an abstract method, whose code isn't known here, is taken as inlined, as are calls C2
     * finds megamorphic at run time (a gap: on the side of more hoisting).
     */
    boolean notInlined(ClassNode cn, MethodNode m, MethodInsnNode call) {
        if (call.owner.equals(cn.name) && call.name.equals(m.name) && call.desc.equals(m.desc)) {
            return true;
        }
        return notInlined.computeIfAbsent(call.owner + "." + call.name + call.desc, k -> {
            String owner = call.owner;
            for (int depth = 0; owner != null && depth < 16 && SiteRewriter.isGuest(owner); depth++) {
                Declared c = declared(owner);
                if (c == null) {
                    return false;
                }
                Boolean made = c.notInlined().get(call.name + call.desc);
                if (made != null) {
                    return made;
                }
                owner = call.getOpcode() == Opcodes.INVOKESTATIC
                                || call.getOpcode() == Opcodes.INVOKESPECIAL && !call.name.equals("<init>")
                                || call.getOpcode() == Opcodes.INVOKEVIRTUAL
                                || call.getOpcode() == Opcodes.INVOKEINTERFACE
                        ? c.superName()
                        : null;
            }
            return false;
        });
    }

    /**
     * A class's superclass, and by each method it declares (name and descriptor) whether C2 calls it rather than
     * inlining it: native, or larger than {@link #FREQ_INLINE_SIZE} (an abstract one is taken as inlined).
     */
    record Declared(String superName, Map<String, Boolean> notInlined) {}

    /** {@link Declared} by class (internal name), {@code Optional.empty()} for one the program hasn't. */
    final Map<String, java.util.Optional<Declared>> declared = new HashMap<>();

    /**
     * What {@code owner} declares, read once for this program, or once in the JVM for a JDK class (its class file is
     * every program's): {@link #notInlined} asks for each method called, and reading the whole class again for each
     * was a fifth of rewriting's time.
     */
    Declared declared(String owner) {
        if (owner.startsWith(Program.SURROGATE)) {
            // A JDK class's or stand-in's: from its class file alone, which is the same for every program in the JVM.
            java.util.Optional<Declared> d = JDK_DECLARED.get(owner);
            if (d == null) {
                d = java.util.Optional.ofNullable(read(owner));
                JDK_DECLARED.put(owner, d);
            }
            return d.orElse(null);
        }
        return declared.computeIfAbsent(owner, o -> java.util.Optional.ofNullable(read(o)))
                .orElse(null);
    }

    /** {@link #declared} for the JDK's classes (surrogate names), for every program. */
    private static final java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<Declared>> JDK_DECLARED =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** What {@code o}'s class file declares, or null if the program hasn't it. */
    Declared read(String o) {
        byte[] bytes;
        try {
            bytes = program.classFile(o);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (bytes == null) {
            return null;
        }
        // Each method's size straight from the reader, without a tree of the class's code.
        Map<String, Boolean> made = new HashMap<>();
        String[] superName = new String[1];
        new ClassReader(bytes)
                .accept(
                        new org.objectweb.asm.ClassVisitor(Opcodes.ASM9) {
                            @Override
                            public void visit(
                                    int version,
                                    int access,
                                    String name,
                                    String signature,
                                    String superclass,
                                    String[] interfaces) {
                                superName[0] = superclass;
                            }

                            @Override
                            public org.objectweb.asm.MethodVisitor visitMethod(
                                    int access, String name, String descriptor, String signature, String[] exceptions) {
                                String key = name + descriptor;
                                if ((access & Opcodes.ACC_NATIVE) != 0) {
                                    made.putIfAbsent(key, true);
                                    return null;
                                }
                                if ((access & Opcodes.ACC_ABSTRACT) != 0 || made.containsKey(key)) {
                                    made.putIfAbsent(key, false);
                                    return null;
                                }
                                return new CodeSizeEvaluator(null) {
                                    @Override
                                    public void visitEnd() {
                                        made.putIfAbsent(key, getMinSize() > FREQ_INLINE_SIZE);
                                    }
                                };
                            }
                        },
                        ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return new Declared(superName[0], made);
    }
}

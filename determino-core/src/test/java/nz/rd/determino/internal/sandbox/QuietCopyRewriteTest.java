package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * A copy not stepped inside is rewritten on a path of its own (the "quiet" one), which used to run before the
 * rewriter's context was set for the class: what it asked of the context was the class rewritten before, or nothing.
 */
class QuietCopyRewriteTest {
    /** A copy of {@code java.util.HashMap$Probe}, whose code makes a {@code StringUTF16.CharsSpliterator}. */
    private static byte[] probe() {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "java/util/HashMap$Probe", null, "java/lang/Object", null);
        MethodVisitor m = cw.visitMethod(
                Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "chars", "([B)Ljava/lang/Object;", null, null);
        m.visitCode();
        // Not public, and a java.util interface's (Spliterator.OfInt), which the run copies: a bridged new, then the
        // object as the run's interface, made in the copy's own class.
        m.visitTypeInsn(Opcodes.NEW, "java/lang/StringUTF16$CharsSpliterator");
        m.visitInsn(Opcodes.DUP);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitLdcInsn(0);
        m.visitMethodInsn(
                Opcodes.INVOKESPECIAL, "java/lang/StringUTF16$CharsSpliterator", "<init>", "([BI)V", false);
        m.visitInsn(Opcodes.ARETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static List<Object> constants(byte[] classFile) {
        ClassNode cn = new ClassNode();
        new ClassReader(classFile).accept(cn, 0);
        List<Object> out = new ArrayList<>();
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode i : m.instructions) {
                if (i instanceof LdcInsnNode l) {
                    out.add(l.cst);
                }
            }
        }
        return out;
    }

    @Test
    void aQuietCopysBridgedNewNamesItsOwnClass() throws Exception {
        Program p = new Program(QuietCopyRewriteTest.class.getClassLoader());
        assertFalse(p.view(Program.SURROGATE + "java/util/HashMap$Probe").steppedInside());
        Type own = Type.getObjectType(Program.SURROGATE + "java/util/HashMap$Probe");
        // First in a rewriter: there was no class before (it threw).
        assertEquals(List.of(0, own), constants(new SiteRewriter(p, p.sites).rewrite(probe())));
        // After a program class: not that class's name.
        SiteRewriter r = new SiteRewriter(p, p.sites);
        r.rewrite(classFile(QuietCopyRewriteTest.class));
        assertEquals(List.of(0, own), constants(r.rewrite(probe())));
    }

    private static byte[] classFile(Class<?> c) throws Exception {
        try (var in = c.getResourceAsStream(c.getSimpleName() + ".class")) {
            return in.readAllBytes();
        }
    }
}

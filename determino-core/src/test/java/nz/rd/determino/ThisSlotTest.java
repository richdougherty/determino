package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.DefinedClass;
import java.util.Base64;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Methods that don't have {@code this} in its slot all the way through, which javac never makes and other compilers do
 * (Clojure's didn't start: a VerifyError). A run's code around a method, on its way in and out, says or needs
 * otherwise. Each is called, plain and synchronized, returns and throws, and says whether it has the lock then and after.
 */
@Tag("reproducer")
class ThisSlotTest {
    private static final String NAME = "examples/DefinedClass$Slots";
    private static final String OBJECT = "Ljava/lang/Object;";
    private static final String[] BODIES = {"unreached", "cleared", "wide"};

    /** Code that nothing reaches, for which ASM gives a frame without locals. */
    private static void unreached(MethodVisitor m) {
        Label on = new Label();
        m.visitJumpInsn(Opcodes.GOTO, on);
        m.visitInsn(Opcodes.ACONST_NULL);
        m.visitInsn(Opcodes.ATHROW);
        m.visitLabel(on);
    }

    /** Clojure's: the slot is let go of before the last call. With a jump after it, whose frame has what is there now. */
    private static void cleared(MethodVisitor m) {
        m.visitInsn(Opcodes.ACONST_NULL);
        m.visitVarInsn(Opcodes.ASTORE, 0);
        jump(m);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitInsn(Opcodes.POP);
    }

    /** A long over {@code this} and the first argument. */
    private static void wide(MethodVisitor m) {
        m.visitInsn(Opcodes.LCONST_1);
        m.visitVarInsn(Opcodes.LSTORE, 0);
        jump(m);
        m.visitVarInsn(Opcodes.LLOAD, 0);
        m.visitInsn(Opcodes.POP2);
    }

    private static void jump(MethodVisitor m) {
        Label on = new Label();
        m.visitVarInsn(Opcodes.ILOAD, 3);
        m.visitJumpInsn(Opcodes.IFEQ, on);
        m.visitInsn(Opcodes.NOP);
        m.visitLabel(on);
    }

    /** Each {@code String name(Object unused, Object self, boolean fails)}, and {@code go()}, which calls them all. */
    private static byte[] slots() {
        ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        w.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, NAME, null, "java/lang/Object", null);
        MethodVisitor init = w.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(0, 0);
        MethodVisitor go = w.visitMethod(
                Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "go", "()Ljava/lang/String;", null, null);
        go.visitTypeInsn(Opcodes.NEW, NAME);
        go.visitInsn(Opcodes.DUP);
        go.visitMethodInsn(Opcodes.INVOKESPECIAL, NAME, "<init>", "()V", false);
        go.visitVarInsn(Opcodes.ASTORE, 0);
        go.visitLdcInsn("");
        go.visitVarInsn(Opcodes.ASTORE, 1);
        String desc = "(" + OBJECT + OBJECT + "Z)Ljava/lang/String;";
        for (String body : BODIES) {
            for (int access : new int[] {0, Opcodes.ACC_SYNCHRONIZED}) {
                String name = body + (access == 0 ? "" : "Locked");
                MethodVisitor m = w.visitMethod(Opcodes.ACC_PUBLIC | access, name, desc, null, null);
                switch (body) {
                    case "unreached" -> unreached(m);
                    case "cleared" -> cleared(m);
                    default -> wide(m);
                }
                Label returns = new Label();
                m.visitVarInsn(Opcodes.ILOAD, 3);
                m.visitJumpInsn(Opcodes.IFEQ, returns);
                m.visitTypeInsn(Opcodes.NEW, "java/lang/IllegalStateException");
                m.visitInsn(Opcodes.DUP);
                m.visitMethodInsn(
                        Opcodes.INVOKESPECIAL, "java/lang/IllegalStateException", "<init>", "()V", false);
                m.visitInsn(Opcodes.ATHROW);
                m.visitLabel(returns);
                m.visitVarInsn(Opcodes.ALOAD, 2);
                m.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Thread", "holdsLock", "(" + OBJECT + ")Z", false);
                m.visitMethodInsn(
                        Opcodes.INVOKESTATIC, "java/lang/String", "valueOf", "(Z)Ljava/lang/String;", false);
                m.visitInsn(Opcodes.ARETURN);
                m.visitMaxs(0, 0);

                add(go, " " + name + " ");
                call(go, name, desc, Opcodes.ICONST_0);
                add(go, null);
                Label from = new Label(), to = new Label(), thrown = new Label(), on = new Label();
                go.visitTryCatchBlock(from, to, thrown, "java/lang/IllegalStateException");
                go.visitLabel(from);
                call(go, name, desc, Opcodes.ICONST_1);
                go.visitLabel(to);
                go.visitJumpInsn(Opcodes.GOTO, on);
                go.visitLabel(thrown);
                go.visitInsn(Opcodes.POP);
                go.visitLdcInsn("/thrown/");
                go.visitLabel(on);
                add(go, null);
                go.visitVarInsn(Opcodes.ALOAD, 0);
                go.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Thread", "holdsLock", "(" + OBJECT + ")Z", false);
                go.visitMethodInsn(
                        Opcodes.INVOKESTATIC, "java/lang/String", "valueOf", "(Z)Ljava/lang/String;", false);
                add(go, null);
            }
        }
        go.visitVarInsn(Opcodes.ALOAD, 1);
        go.visitInsn(Opcodes.ARETURN);
        go.visitMaxs(0, 0);
        w.visitEnd();
        return w.toByteArray();
    }

    private static void call(MethodVisitor go, String name, String desc, int fails) {
        go.visitVarInsn(Opcodes.ALOAD, 0);
        go.visitInsn(Opcodes.ACONST_NULL);
        go.visitVarInsn(Opcodes.ALOAD, 0);
        go.visitInsn(fails);
        go.visitMethodInsn(Opcodes.INVOKEVIRTUAL, NAME, name, desc, false);
    }

    /** Adds this to the text in local 1, or, if null, what is on the stack. */
    private static void add(MethodVisitor go, String text) {
        if (text != null) {
            go.visitLdcInsn(text);
        }
        go.visitVarInsn(Opcodes.ALOAD, 1);
        go.visitInsn(Opcodes.SWAP);
        go.visitMethodInsn(
                Opcodes.INVOKEVIRTUAL, "java/lang/String", "concat", "(Ljava/lang/String;)Ljava/lang/String;", false);
        go.visitVarInsn(Opcodes.ASTORE, 1);
    }

    @Test
    void aMethodThatHasNoThisInItsSlot() throws Exception {
        byte[] bytes = slots();
        String expected = (String) new ClassLoader(null) {
            Class<?> define() {
                return defineClass(null, bytes, 0, bytes.length);
            }
        }.define().getMethod("go").invoke(null);
        assertEquals(
                " unreached false/thrown/false unreachedLocked true/thrown/false"
                        + " cleared false/thrown/false clearedLocked true/thrown/false"
                        + " wide false/thrown/false wideLocked true/thrown/false",
                expected);
        String class64 = Base64.getEncoder().encodeToString(bytes);
        for (MemoryModel model : new MemoryModel[] {MemoryModel.SEQUENTIAL, MemoryModel.JMM}) {
            Scenario s = Scenario.main(DefinedClass.class, class64, "go").memoryModel(model);
            assertEquals(expected, s.run(Oracle.usual()).label(), model.name());
            assertEquals(expected, s.preciseGc().run(Oracle.usual()).label(), model + ", its own collector");
        }
    }
}

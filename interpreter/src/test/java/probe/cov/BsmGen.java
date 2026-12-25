package probe.cov;

import static org.objectweb.asm.Opcodes.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Type;

/**
 * Writes the class probe.cov.Bsm, which Java source can't say: call sites (invokedynamic) whose bootstrap methods are
 * the program's own ({@link BsmBoot}). Its run() calls one site twice and another once, and says how often the
 * bootstraps ran.
 */
public class BsmGen {
    public static void main(String[] args) throws Exception {
        ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        w.visit(V21, ACC_PUBLIC | ACC_SUPER, "probe/cov/Bsm", null, "java/lang/Object", null);
        String lmt = "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;";
        MethodVisitor f = w.visitMethod(ACC_STATIC, "f", "(I)I", null, null);
        f.visitCode();
        f.visitVarInsn(ILOAD, 0);
        f.visitInvokeDynamicInsn("twice", "(I)I", new Handle(H_INVOKESTATIC, "probe/cov/BsmBoot", "link", lmt + "Ljava/lang/String;I)Ljava/lang/invoke/CallSite;", false), "tag", 5);
        f.visitInsn(IRETURN);
        f.visitMaxs(0, 0);
        f.visitEnd();
        MethodVisitor r = w.visitMethod(ACC_PUBLIC | ACC_STATIC, "run", "()Ljava/lang/Object;", null, null);
        String sb = "java/lang/StringBuilder";
        r.visitCode();
        r.visitTypeInsn(NEW, sb);
        r.visitInsn(DUP);
        r.visitMethodInsn(INVOKESPECIAL, sb, "<init>", "()V", false);
        for (int x : new int[] {20, 1}) {
            r.visitIntInsn(BIPUSH, x);
            r.visitMethodInsn(INVOKESTATIC, "probe/cov/Bsm", "f", "(I)I", false);
            r.visitMethodInsn(INVOKEVIRTUAL, sb, "append", "(I)L" + sb + ";", false);
            r.visitIntInsn(BIPUSH, ' ');
            r.visitMethodInsn(INVOKEVIRTUAL, sb, "append", "(C)L" + sb + ";", false);
        }
        r.visitInvokeDynamicInsn("word", "()Ljava/lang/String;", new Handle(H_INVOKESTATIC, "probe/cov/BsmBoot", "vary", lmt + "[Ljava/lang/Object;)Ljava/lang/invoke/CallSite;", false),
            "s", 7, 2.5, Type.getObjectType("java/lang/Runnable"), Type.getMethodType("(I)V"));
        r.visitMethodInsn(INVOKEVIRTUAL, sb, "append", "(Ljava/lang/String;)L" + sb + ";", false);
        r.visitFieldInsn(GETSTATIC, "probe/cov/BsmBoot", "calls", "I");
        r.visitMethodInsn(INVOKEVIRTUAL, sb, "append", "(I)L" + sb + ";", false);
        r.visitMethodInsn(INVOKEVIRTUAL, sb, "toString", "()Ljava/lang/String;", false);
        r.visitInsn(ARETURN);
        r.visitMaxs(0, 0);
        r.visitEnd();
        w.visitEnd();
        Path out = Path.of(args.length > 0 ? args[0] : "target/test-classes", "probe/cov/Bsm.class");
        Files.createDirectories(out.getParent());
        Files.write(out, w.toByteArray());
    }
}

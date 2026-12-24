package nz.rd.determino.internal.host;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Where the host agent puts its checks ({@link RealIoTraps}). */
class RealIoTrapsTest {
    /** JDK 25's {@code HotSpotAOTCacheImpl} calls a native of {@code sun.management}'s so, and had no check. */
    @Test
    @Tag("reproducer")
    void aNativeCalledThroughAnotherPackagesInterfaceIsChecked() throws Exception {
        ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        w.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "com/sun/management/internal/Calls", null, "java/lang/Object", null);
        MethodVisitor m = w.visitMethod(
                Opcodes.ACC_STATIC, "calls", "(Lsun/management/VMManagement;)Z", null, null);
        m.visitCode();
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitMethodInsn(
                Opcodes.INVOKEINTERFACE, "sun/management/VMManagement", "endAOTRecording", "()Z", true);
        m.visitInsn(Opcodes.IRETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
        w.visitEnd();
        assertNotNull(new RealIoTraps().rewrite(w.toByteArray()));
    }
}

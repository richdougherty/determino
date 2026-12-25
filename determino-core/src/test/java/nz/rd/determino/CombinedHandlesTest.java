package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.DefinedClass;
import examples.jdk.CombinedHandles;
import java.util.Base64;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * What one part of a method handle stored, the next part sees, on one thread as on a JVM. Under X86_64 the store waited
 * in the thread's buffer, and the JDK's code between the parts reads memory as it is: Nashorn didn't start.
 */
@Tag("reproducer")
class CombinedHandlesTest {
    @ParameterizedTest
    @ValueSource(
            strings = {
                "getter",
                "unreflectedGetter",
                "setter",
                "unreflectedSetter",
                "staticGetter",
                "staticSetter",
                "varHandle",
                "varHandleInvoker",
                "arrayElement",
                "madeRoomFor",
                "arrayElementSet",
                "arrayElementSetAlone",
                "revealed"
            })
    void aPartSeesWhatThePartBeforeItStored(String program) throws Exception {
        for (MemoryModel model : MemoryModel.values()) {
            assertEquals(
                    "FINISHED " + CombinedHandles.class.getMethod(program).invoke(null),
                    Scenario.of(CombinedHandles.class, program)
                            .memoryModel(model)
                            .run(Oracle.usual())
                            .toString(),
                    program + " under " + model);
        }
    }

    /** No call of the program's makes this handle: the JVM does, from the class file. */
    @Test
    void aHandleThatIsAConstantOfAClassFileDoesToo() {
        ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        w.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "examples/DefinedClass$Constant", null, "java/lang/Object", null);
        MethodVisitor run = w.visitMethod(
                Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "()Ljava/lang/String;", null, null);
        run.visitLdcInsn(new Handle(Opcodes.H_GETFIELD, "examples/jdk/CombinedHandles$Cell", "n", "I", false));
        run.visitMethodInsn(
                Opcodes.INVOKESTATIC,
                "examples/jdk/CombinedHandles",
                "withConstant",
                "(Ljava/lang/invoke/MethodHandle;)Ljava/lang/String;",
                false);
        run.visitInsn(Opcodes.ARETURN);
        run.visitMaxs(0, 0);
        w.visitEnd();
        String bytes = Base64.getEncoder().encodeToString(w.toByteArray());
        assertEquals(
                "1",
                Scenario.main(DefinedClass.class, bytes)
                        .memoryModel(MemoryModel.X86_64)
                        .run(Oracle.usual())
                        .label()
                        .strip());
    }
}

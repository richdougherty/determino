package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodNode;

/** What a JDK copy's statics are set back to, for the next run on the same classes. */
class CopiedStaticsTest {
    /**
     * A copy not stepped inside has its static initialiser run once by the JVM, so the count of processors it set must
     * not be set back to 0 between runs. (On JDK 21 the field is final, and never is.)
     */
    @Tag("reproducer")
    @Test
    void aConcurrentHashMapsCountOfProcessorsIsNotSetBack() throws Exception {
        Program p = new Program(CopiedStaticsTest.class.getClassLoader(), Rewriting.NONE);
        ClassNode cn = new ClassNode();
        new ClassReader(p.guestClass(Program.SURROGATE.replace('/', '.') + "java.util.concurrent.ConcurrentHashMap")).accept(cn, 0);
        assertTrue(cn.fields.stream().anyMatch(f -> f.name.equals("NCPU")), "the field is still there");
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode insn : m.instructions) {
                assertFalse(m.name.equals(StaticInits.RESET) && insn instanceof FieldInsnNode f && f.name.equals("NCPU"), "NCPU is set back");
            }
        }
    }
}

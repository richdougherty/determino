package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * {@link Lambdas#linksDynamically}, a look at the constant pool's tags, says yes exactly where some instruction
 * is an {@code invokedynamic} or loads a dynamic constant: what the passes it lets the rewriter skip look for.
 */
class LinksDynamicallyTest {
    private static boolean inCode(byte[] classFile) {
        ClassNode cn = new ClassNode();
        new ClassReader(classFile).accept(cn, 0);
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode insn : m.instructions) {
                if (insn instanceof InvokeDynamicInsnNode
                        || insn instanceof LdcInsnNode l && l.cst instanceof ConstantDynamic) {
                    return true;
                }
            }
        }
        return false;
    }

    @Test
    void theConstantPoolSaysWhatTheCodeDoes() throws IOException {
        FileSystem jrt = FileSystems.getFileSystem(URI.create("jrt:/"));
        int classes = 0, dynamic = 0;
        for (String dir : List.of("java.base/java/util", "java.base/java/lang", "java.base/java/time")) {
            try (Stream<Path> files = Files.walk(jrt.getPath("/modules", dir))) {
                for (Path p : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".class"))::iterator) {
                    byte[] b = Files.readAllBytes(p);
                    boolean said = Lambdas.linksDynamically(new ClassReader(b), b);
                    assertEquals(inCode(b), said, p.toString());
                    classes++;
                    dynamic += said ? 1 : 0;
                }
            }
        }
        // Enough of both kinds that the comparison means something (longs and doubles' two slots among them).
        assertTrue(classes > 1000 && dynamic > 50 && classes - dynamic > 500, classes + " classes, " + dynamic);
    }
}

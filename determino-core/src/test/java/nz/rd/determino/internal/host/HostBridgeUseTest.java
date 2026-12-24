package nz.rd.determino.internal.host;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import nz.rd.determino.Scenario;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * The JDK calls the copies of {@code internal.hostbridge}'s classes that the agent defines in the boot loader; determino's
 * own code may have others (used before the agent was in, or by a loader that asks itself first). So determino's code
 * keeps nothing in them and reads nothing from them: what one copy is told, the other doesn't know. The agent sets the
 * boot loader's by reflection.
 */
class HostBridgeUseTest {
    private static final String PACKAGE = "nz/rd/determino/internal/hostbridge/";

    /** Functions of their arguments alone, the same in any copy. */
    private static final Set<String> PURE =
            Set.of("HostBridge.hostPath", "HostBridge.posix_canonicalize", "HostBridge.posix_normalize");

    @Test
    void determinosOwnCodeKeepsNothingInTheBootLoadersClasses() throws Exception {
        Path classes = Path.of(Scenario.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Set<String> used = new TreeSet<>();
        List<Path> files;
        try (Stream<Path> all = Files.walk(classes)) {
            files = all.filter(p -> p.toString().endsWith(".class")).toList();
        }
        assertTrue(files.size() > 300, files.size() + " classes in " + classes);
        for (Path file : files) {
            uses(file, used);
        }
        assertEquals(PURE, used);
    }

    /** Adds the members of the package's classes that a class outside it names. */
    private static void uses(Path file, Set<String> used) throws IOException {
        ClassReader reader = new ClassReader(Files.readAllBytes(file));
        if (reader.getClassName().startsWith(PACKAGE)) {
            return;
        }
        reader.accept(
                new ClassVisitor(Opcodes.ASM9) {
                    @Override
                    public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] thrown) {
                        return new MethodVisitor(Opcodes.ASM9) {
                            @Override
                            public void visitFieldInsn(int op, String owner, String member, String type) {
                                named(owner, member);
                            }

                            @Override
                            public void visitMethodInsn(int op, String owner, String member, String type, boolean itf) {
                                named(owner, member);
                            }

                            @Override
                            public void visitInvokeDynamicInsn(String n, String d, Handle bootstrap, Object... args) {
                                for (Object a : args) {
                                    if (a instanceof Handle h) {
                                        named(h.getOwner(), h.getName());
                                    }
                                }
                            }
                        };
                    }

                    private void named(String owner, String member) {
                        if (owner.startsWith(PACKAGE)) {
                            used.add(owner.substring(PACKAGE.length()) + "." + member);
                        }
                    }
                },
                ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    }
}

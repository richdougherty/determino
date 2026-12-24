package nz.rd.determino.internal.host;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** What the real I/O guard takes for determino's own work ({@link RealIoGuard}). */
class RealIoGuardTest {
    private static final String INTERNAL = "nz/rd/determino/internal/";

    /**
     * A call that one of determino's classes makes for the program is the program's, so each class that the program's code
     * calls is one that the guard looks past; all but two, which ask the host for determino. A new one that this finds goes
     * into {@code RealIoGuard.ANSWER}, or gets a name that ends in {@code Rt}.
     */
    @Test
    void whatProgramsCallIsNotTrusted() throws Exception {
        Set<String> called = calledByPrograms();
        assertTrue(called.size() > 25, called.toString());
        assertEquals(
                Set.of(INTERNAL + "sandbox/HostRt", INTERNAL + "sandbox/BeansRt"),
                called.stream()
                        .filter(c -> !RealIoGuard.answersPrograms(c.replace('/', '.')))
                        .collect(Collectors.toCollection(TreeSet::new)));
    }

    /** Which class has {@code InetAddress}'s natives depends on whether the host has IPv6, and a run's outcome doesn't. */
    @Test
    @Tag("reproducer")
    void aHostWithIPv6IsToldOfAsOneWithout() throws Exception {
        Set<String> public4 = publicNames("java.net.Inet4AddressImpl");
        assertEquals(
                Set.of(
                        "java.net.InetAddress.getAllByName",
                        "java.net.InetAddress.getHostName",
                        "java.net.InetAddress.getLocalHost",
                        "java.net.InetAddress.isReachable"),
                public4);
        assertEquals(public4, publicNames("java.net.Inet6AddressImpl"));
    }

    /** So that a class whose name changes is not left out, or one that programs' code runs in put in, without a thought. */
    @Test
    void whoAsksForDeterminoIsNamed() throws Exception {
        for (String c : Set.of("Program", "ClassPath", "ClassPathUrls", "HostRt", "BeansRt")) {
            assertTrue(RealIoGuard.asksForItself(Class.forName(INTERNAL.replace('/', '.') + "sandbox." + c)), c);
        }
        for (String c : Set.of("Threads", "FilesRt", "JvmGlobals", "Machine")) {
            assertTrue(!RealIoGuard.asksForItself(Class.forName(INTERNAL.replace('/', '.') + "sandbox." + c)), c);
        }
    }

    private static Set<String> publicNames(String type) throws Exception {
        return Stream.of(Class.forName(type).getDeclaredMethods())
                .filter(m -> Modifier.isNative(m.getModifiers()) && !Modifier.isStatic(m.getModifiers()))
                .map(m -> RealIoGuard.named(type + "." + m.getName()))
                .collect(Collectors.toSet());
    }

    /** Those with a hook ({@code @InsteadOf}), those named {@code ...Rt}, and those that the rewriter names in what it writes. */
    private static Set<String> calledByPrograms() throws Exception {
        Path classes = Path.of(RealIoGuard.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation()
                .toURI());
        Set<String> called = new TreeSet<>();
        try (var files = Files.walk(classes.resolve(INTERNAL + "sandbox"))) {
            for (Path file : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".class"))::iterator) {
                ClassReader reader = new ClassReader(Files.readAllBytes(file));
                String name = reader.getClassName();
                if (name.endsWith("Rt")) {
                    called.add(name);
                }
                reader.accept(new Names(name, called), ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            }
        }
        return called;
    }

    private static final class Names extends ClassVisitor {
        private final String name;
        private final Set<String> called;

        Names(String name, Set<String> called) {
            super(Opcodes.ASM9);
            this.name = name;
            this.called = called;
        }

        @Override
        public MethodVisitor visitMethod(int access, String method, String desc, String sig, String[] thrown) {
            return new MethodVisitor(Opcodes.ASM9) {
                private Object last;

                @Override
                public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                    if (annotation.equals("L" + INTERNAL + "sandbox/InsteadOf;")) {
                        called.add(name);
                    }
                    return null;
                }

                @Override
                public void visitLdcInsn(Object value) {
                    last = value;
                    if (value instanceof String s && s.matches(INTERNAL + "(sandbox|jdk)/\\w+")) {
                        called.add(s);
                    }
                }

                @Override
                public void visitMethodInsn(int op, String owner, String called, String desc, boolean itf) {
                    if (called.equals("getInternalName") && last instanceof Type t) {
                        String of = t.getInternalName();
                        if (of.startsWith(INTERNAL) && !of.equals(name)) {
                            Names.this.called.add(of);
                        }
                    }
                    last = null;
                }
            };
        }
    }
}

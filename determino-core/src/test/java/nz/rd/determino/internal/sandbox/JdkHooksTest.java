package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

class JdkHooksTest {
    /** One that named no method would never be called: the JDK's own would run, and reach the host. */
    @Test
    void eachHookNamesAMethodOfThisJdk() {
        List<String> wrong = JdkHooks.keys().stream().filter(key -> !inTheJdk(key)).sorted().toList();
        assertEquals(List.of(), wrong);
    }

    /**
     * Copies that aren't stepped inside are rewritten on a path of their own, which doesn't look in the table: what a hook
     * of {@link InsteadOf.Code#ALL} stands for and they still call. An identity hash was among them, and an
     * {@code IdentityHashMap} had another order in every run. The ones left: a pause that isn't needed where nothing
     * else runs, and handles on a copy's own fields.
     */
    @Test
    void whatCopiesNotSteppedInsideCallAsItIs() throws Exception {
        Program p = new Program(JdkHooksTest.class.getClassLoader(), Rewriting.NONE);
        Set<String> found = new TreeSet<>();
        int copies = 0;
        try (Stream<Path> files = Files.walk(FileSystems.getFileSystem(URI.create("jrt:/")).getPath("/modules/java.base/java"))) {
            for (Path file : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".class"))::iterator) {
                String name = file.toString().substring("/modules/java.base/".length()).replace(".class", "");
                if (!p.hasSurrogate(name) || p.view(Program.SURROGATE + name).steppedInside()) {
                    continue;
                }
                copies++;
                ClassNode copy = new ClassNode();
                new ClassReader(p.guestClass((Program.SURROGATE + name).replace('/', '.'))).accept(copy, 0);
                for (MethodNode m : copy.methods) {
                    for (AbstractInsnNode i : m.instructions) {
                        if (i instanceof MethodInsnNode call && JdkHooks.everywhere(call)) {
                            found.add(call.owner + "." + call.name);
                        }
                    }
                }
            }
        }
        assertTrue(copies > 900, copies + " copies");
        assertEquals(
                Set.of(
                        "java/lang/Thread.onSpinWait",
                        "java/lang/Thread.yield",
                        "java/lang/invoke/MethodHandles$Lookup.findVarHandle"),
                found);
    }

    /** What has neither a hook nor a use as it is ends a run by name: a method that a new JDK brings shows here. */
    @Test
    void theRestOfFileAndFilesIsRefused() {
        List<String> refused = Stream.of(java.io.File.class, java.nio.file.Files.class)
                .flatMap(c -> Stream.of(c.getMethods())
                        .filter(m -> m.getDeclaringClass() == c && !m.isBridge())
                        .filter(m -> c != java.io.File.class || !JdkRefusals.FILE_PURE.contains(m.getName()))
                        .filter(m -> !JdkHooks.keys()
                                .contains(Type.getInternalName(c) + (Modifier.isStatic(m.getModifiers()) ? "." : "#") + sig(m)))
                        .map(m -> c.getSimpleName() + "." + m.getName()))
                .sorted()
                .toList();
        assertEquals(
                List.of(
                        "File.toURL",
                        "Files.createLink",
                        "Files.createSymbolicLink",
                        "Files.getAttribute",
                        "Files.mismatch",
                        "Files.probeContentType",
                        "Files.readAttributes",
                        "Files.readSymbolicLink",
                        "Files.setAttribute",
                        "Files.setOwner",
                        "Files.setPosixFilePermissions"),
                refused);
    }

    /** What of java.time reads the system clock with none given has a hook: a new one of a new JDK shows here. */
    @Test
    void everyWayToTheTimeWithoutAClockIsHooked() throws Exception {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(FileSystems.getFileSystem(URI.create("jrt:/")).getPath("/modules/java.base/java/time"))) {
            for (Path file : (Iterable<Path>) files::iterator) {
                String name = file.toString().substring("/modules/java.base/".length());
                if (!name.endsWith(".class")) {
                    continue;
                }
                Class<?> c = Class.forName(name.substring(0, name.length() - 6).replace('/', '.'), false, null);
                for (Method m : c.getDeclaredMethods()) {
                    if (Modifier.isPublic(c.getModifiers() & m.getModifiers())
                            && !m.isBridge()
                            && m.getName().matches("now|dateNow|system.*|tick.+")
                            && !List.of(m.getParameterTypes()).contains(java.time.Clock.class)) {
                        found.add(Type.getInternalName(c) + (Modifier.isStatic(m.getModifiers()) ? "." : "#") + sig(m));
                    }
                }
            }
        }
        assertTrue(found.size() > 40, found.toString());
        assertEquals(List.of(), found.stream().filter(key -> !JdkHooks.keys().contains(key)).toList());
    }

    /** One that named no method would refuse nothing. The preview API differs between JDKs. */
    @Test
    void eachRefusalNamesAMethodOfThisJdk() {
        List<String> wrong = JdkRefusals.keys().stream()
                .filter(key -> {
                    int dot = key.lastIndexOf('.');
                    String name = key.substring(dot + 1);
                    try {
                        Class<?> c = Class.forName(
                                key.substring(0, dot).replace('/', '.'), false, ClassLoader.getPlatformClassLoader());
                        return name.equals("<init>")
                                ? c.getDeclaredConstructors().length == 0
                                : Stream.concat(Stream.of(c.getMethods()), Stream.of(c.getDeclaredMethods()))
                                        .noneMatch(m -> m.getName().equals(name));
                    } catch (ClassNotFoundException e) {
                        return true;
                    }
                })
                .sorted()
                .toList();
        String scope = "java/util/concurrent/StructuredTaskScope";
        assertEquals(
                Runtime.version().feature() < 25
                        ? List.of(scope + ".open")
                        : List.of(scope + "$ShutdownOnFailure.<init>", scope + "$ShutdownOnSuccess.<init>", scope + ".<init>"),
                wrong);
    }

    private static boolean inTheJdk(String key) {
        int dot = Math.max(key.indexOf('.'), Math.max(key.indexOf('#'), key.indexOf('^')));
        boolean instance = key.charAt(dot) != '.';
        try {
            Class<?> c = Class.forName(key.substring(0, dot).replace('/', '.'), false, null);
            return Stream.concat(Stream.of(c.getMethods()), Stream.of(c.getDeclaredMethods()))
                    .anyMatch(m -> Modifier.isStatic(m.getModifiers()) != instance && key.substring(dot + 1).equals(sig(m)));
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    private static String sig(Method m) {
        return m.getName() + Type.getMethodDescriptor(m);
    }
}

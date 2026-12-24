package nz.rd.determino.internal.jdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import nz.rd.determino.internal.jdk.JdkClasses.Entry;
import nz.rd.determino.internal.jdk.JdkClasses.Kind;
import nz.rd.determino.internal.scope.Scope;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The release's table of JDK classes ({@link JdkClasses}): what it names exists, it is unambiguous, and a few answers. The edition's words are EditionTableTest's. */
class JdkClassesTest {
    /** Every class of the running JDK, by binary name. */
    private static List<String> jdk;

    @BeforeAll
    static void jdkClasses() throws IOException {
        Path modules = FileSystems.getFileSystem(URI.create("jrt:/")).getPath("/modules");
        List<String> names = new ArrayList<>();
        try (Stream<Path> ms = Files.list(modules)) {
            for (Path module : ms.toList()) {
                names.addAll(classes(module));
            }
        }
        jdk = names;
    }

    /** The classes in a directory of class files, by binary name. */
    private static List<String> classes(Path root) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            // The class's name from its path's names: the host's separator is \ on Windows.
            return files.map(p -> root.relativize(p).toString().replace(root.getFileSystem().getSeparator(), "/"))
                    .filter(n -> n.endsWith(".class") && !n.equals("module-info.class"))
                    .map(n -> n.substring(0, n.length() - ".class".length()).replace('/', '.'))
                    .toList();
        }
    }

    @Test
    void everyEntryNamesClassesOfTheRunningJdk() {
        Set<String> classes = Set.copyOf(jdk);
        List<String> wrong = new ArrayList<>();
        for (Entry e : JdkClasses.ENTRIES) {
            String text = e.scope().toString();
            boolean exists = text.endsWith("*")
                    ? jdk.stream().anyMatch(e.scope()::matchesClass)
                    : classes.contains(text);
            // A stand-in's own helper takes the name of no JDK class; some lines name classes of later or earlier JDKs
            // only.
            int feature = Runtime.version().feature();
            if (exists != (!e.own() && feature >= e.since() && feature < e.before())) {
                wrong.add(text + (exists ? " is in" : " isn't in") + " JDK " + Runtime.version().feature());
            }
        }
        assertEquals(List.of(), wrong);
    }

    @Test
    void noClassIsNamedAsCloselyByTwoEntriesThatDisagree() {
        // Each setting, null where an entry doesn't give it.
        List<Function<Entry, Object>> settings = List.of(
                Entry::kind, Entry::standIn, e -> e.asProgram() ? true : null, Entry::audited);
        for (String c : jdk) {
            for (Function<Entry, Object> setting : settings) {
                Entry best = null;
                for (Entry e : JdkClasses.ENTRIES) {
                    if (setting.apply(e) == null || !e.scope().matchesClass(c)) {
                        continue;
                    }
                    int closer = best == null ? 1 : e.scope().compareTo(best.scope());
                    if (closer == 0) {
                        assertEquals(setting.apply(best), setting.apply(e), c + ": " + best + " and " + e);
                    }
                    if (closer > 0) {
                        best = e;
                    }
                }
            }
        }
    }

    @Test
    void wellKnownAnswers() {
        assertEquals(Kind.KERNEL, JdkClasses.kind("java.lang.String"));
        assertEquals(Kind.KERNEL, JdkClasses.kind("java.lang.Thread$State"));
        assertEquals(Kind.KERNEL, JdkClasses.kind("java.lang.invoke.LambdaForm$Name"));
        assertEquals(Kind.KERNEL, JdkClasses.kind("java.lang.IllegalStateException"));
        assertEquals(Kind.OUTSIDE, JdkClasses.kind("java.lang.ThreadLocal"));

        assertEquals(Kind.SURROGATE, JdkClasses.kind("java.util.concurrent.ConcurrentHashMap$Node"));
        assertEquals(Kind.SURROGATE, JdkClasses.kind("java.util.concurrent.ThreadLocalRandom"));
        assertEquals(Kind.SURROGATE, JdkClasses.kind("java/util/logging/Logger"));
        assertEquals(Kind.SURROGATE, JdkClasses.kind("jdk.internal.net.http.common.Utils"));
        assertTrue(JdkClasses.asProgram("java.net.http.HttpClient"));
        assertEquals(Kind.OUTSIDE, JdkClasses.kind("java.util.concurrent.locks.ReentrantLock"));
        assertEquals(Kind.OUTSIDE, JdkClasses.kind("java.util.ArrayList"));

        assertEquals(Kind.STAND_IN, JdkClasses.kind("java.net.Socket"));
        assertEquals("determino.replace.java.net.Socket", JdkClasses.standIn("java/net/Socket"));
        assertEquals(Kind.STAND_IN, JdkClasses.kind("java.lang.ref.WeakReference"));
        assertTrue(JdkClasses.inKernel("java.lang.ref.WeakReference"), "the host's is the collector's");
        assertFalse(JdkClasses.inKernel("java.net.Socket"));
        assertEquals(
                "nz.rd.determino.internal.jdk.ClassLoaderValue",
                JdkClasses.standIn("jdk/internal/loader/ClassLoaderValue"));
        assertTrue(JdkClasses.isSharedStandIn("nz/rd/determino/internal/jdk/ClassLoaderValue"));
        assertFalse(JdkClasses.isSharedStandIn("determino.replace.java.net.Socket"));
        assertEquals(Kind.OUTSIDE, JdkClasses.kind("java.net.InetAddress"));
    }

    @Test
    void theStandInsAreTheSandboxsClassesAndAllOfThem() throws IOException, URISyntaxException {
        ClassLoader loader = JdkClasses.class.getClassLoader();
        Set<String> listed = new TreeSet<>();
        for (Entry e : JdkClasses.ENTRIES) {
            if (e.standIn() == null) {
                continue;
            }
            String path = e.standIn().replace('.', '/') + ".class";
            assertNotNull(loader.getResource(path), e + ": no " + path);
            if (e.standIn().startsWith(JdkClasses.REPLACEMENT)) {
                // Thread$Builder's is nested in a class that only holds it.
                listed.add(e.scope().toString().replaceFirst("\\$.*", ""));
            }
        }
        Path root = Path.of(Objects.requireNonNull(loader.getResource("determino/replace/java/net/Socket.class"))
                        .toURI())
                .getParent()
                .getParent()
                .getParent();
        Set<String> present = classes(root).stream()
                .filter(c -> c.indexOf('$') < 0)
                .collect(Collectors.toCollection(TreeSet::new));
        assertEquals(present, listed);
    }
}

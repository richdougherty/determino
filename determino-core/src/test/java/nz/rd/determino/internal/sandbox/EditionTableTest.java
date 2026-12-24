package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import nz.rd.determino.internal.edition.E2026_12;
import nz.rd.determino.internal.scope.Scope;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The 2026-12 editions' JDK table ({@link E2026_12}, read by {@link JdkTable}): it never changes, what it names exists,
 * no class is named as closely by two lines that disagree, and a few answers.
 */
class EditionTableTest {
    /** Every class of the running JDK, by binary name. */
    private static List<String> jdk;

    @BeforeAll
    static void jdkClasses() throws IOException {
        Path modules = FileSystems.getFileSystem(URI.create("jrt:/")).getPath("/modules");
        List<String> names = new ArrayList<>();
        try (Stream<Path> ms = Files.list(modules)) {
            for (Path module : ms.toList()) {
                try (Stream<Path> files = Files.walk(module)) {
                    files.map(p -> module.relativize(p).toString())
                            .filter(n -> n.endsWith(".class") && !n.equals("module-info.class"))
                            .map(n -> n.substring(0, n.length() - ".class".length()).replace('/', '.'))
                            .forEach(names::add);
                }
            }
        }
        jdk = names;
    }

    /**
     * A dated table never changes meaning: a schedule
     * recorded under 2026-12 replays under the same table. A change here belongs in a new edition, with a new table.
     */
    @Test
    void theDatedTableIsAsRecorded() throws NoSuchAlgorithmException {
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        for (String part : List.of(
                E2026_12.CLASSES,
                E2026_12.JAVA_UTIL,
                String.join(",", E2026_12.CONCURRENCY),
                String.join(",", E2026_12.RACY_COLLECTIONS),
                String.join(",", E2026_12.RACY_TEXT))) {
            d.update(meaning(part).getBytes(StandardCharsets.UTF_8));
            d.update((byte) 0);
        }
        assertEquals(
                "cc9a0e43d83d5b3e688f3c6ff8c2befaafbab06e9cb35e22a9f782a15428191a",
                HexFormat.of().formatHex(d.digest()),
                "the 2026-12 JDK table changed: a change goes in a new edition");
    }

    /**
     * A table's text without its comments, spacing and the JDKs a line's classes are in ({@code since=}, {@code
     * before=}: facts of the JDK, not the edition's): what it means.
     */
    private static String meaning(String text) {
        StringBuilder b = new StringBuilder();
        for (String l : text.split("\n")) {
            String s = l.strip();
            if (!s.isEmpty() && !s.startsWith("#")) {
                b.append(Stream.of(s.split("\\s+"))
                                .filter(w -> !w.startsWith("since=") && !w.startsWith("before="))
                                .collect(Collectors.joining(" ")))
                        .append('\n');
            }
        }
        return b.toString();
    }

    /** One line of a table's text: its scope, its words and the JDKs that have its classes. */
    private record Line(Scope scope, Set<String> words, int since, int before) {}

    private static List<Line> lines(String text) {
        List<Line> out = new ArrayList<>();
        for (String l : text.split("\n")) {
            String[] w = l.strip().split("\\s+");
            if (w[0].isEmpty() || w[0].startsWith("#")) {
                continue;
            }
            int since = 0;
            int before = Integer.MAX_VALUE;
            Set<String> words = new java.util.HashSet<>();
            for (int i = 1; i < w.length; i++) {
                if (w[i].startsWith("since=")) {
                    since = Integer.parseInt(w[i].substring("since=".length()));
                } else if (w[i].startsWith("before=")) {
                    before = Integer.parseInt(w[i].substring("before=".length()));
                } else {
                    words.add(w[i]);
                }
            }
            out.add(new Line(Scope.parse(w[0]), words, since, before));
        }
        return out;
    }

    @Test
    void everyLineNamesClassesOfTheRunningJdk() {
        Set<String> classes = Set.copyOf(jdk);
        List<String> wrong = new ArrayList<>();
        for (String text : List.of(E2026_12.CLASSES, E2026_12.JAVA_UTIL)) {
            for (Line l : lines(text)) {
                String s = l.scope().toString();
                boolean exists = s.endsWith("*") || s.equals("jdk")
                        ? jdk.stream().anyMatch(l.scope()::matchesClass)
                        : classes.contains(s);
                int feature = Runtime.version().feature();
                if (exists != (feature >= l.since() && feature < l.before())) {
                    wrong.add(s + (exists ? " is in" : " isn't in") + " JDK " + Runtime.version().feature());
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    /** Each setting the words give: the words that give it, which disagree with one another. */
    private static final List<Set<String>> SETTINGS =
            List.of(Set.of("sync", "no-sync"), Set.of("stepped", "unstepped"), Set.of("immutable"), Set.of("dependency-ordering"));

    @Test
    void noClassIsNamedAsCloselyByTwoLinesThatDisagree() {
        for (String text : List.of(E2026_12.CLASSES, E2026_12.JAVA_UTIL)) {
            List<Line> lines = lines(text);
            for (String c : jdk) {
                for (Set<String> setting : SETTINGS) {
                    Line best = null;
                    for (Line l : lines) {
                        if (l.scope().matchesClass(c) && l.words().stream().anyMatch(setting::contains)) {
                            if (best == null || l.scope().compareTo(best.scope()) > 0) {
                                best = l;
                            } else if (l.scope().compareTo(best.scope()) == 0) {
                                Set<String> a = new java.util.HashSet<>(best.words()), b = new java.util.HashSet<>(l.words());
                                a.retainAll(setting);
                                b.retainAll(setting);
                                assertEquals(a, b, c + ": " + best.scope() + " and " + l.scope());
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    void wellKnownAnswers() {
        JdkTable t = JdkTable.E2026_12_TABLE;
        assertFalse(t.callSynchronises("java/lang/String"));
        assertTrue(t.callSynchronises("java.lang.Thread"), "java.lang.Thread*");
        assertFalse(t.callSynchronises("java.lang.ThreadLocal"), "closer than java.lang.Thread*");
        assertTrue(t.callSynchronises("java.util.concurrent.ConcurrentHashMap"));
        assertFalse(t.reviewed("java.util.Currency"));
        assertTrue(t.callSynchronises("java.util.Currency"), "not reviewed: taken to synchronise");
        assertTrue(t.reviewed("[Ljava.lang.Thread;"), "an array has no code of its own");
        assertFalse(t.callSynchronises("[Ljava.lang.Thread;"));
        assertTrue(t.ordersDependencies("determino.surrogate.java.util.concurrent.ConcurrentSkipListMap"), "the jdk line");
        assertFalse(t.ordersDependencies("java.util.concurrent.ConcurrentSkipListMap"), "only a copy");
    }

    /** A test's own table: these lines over the 2026-12 class lines, and nothing else changed. */
    @Test
    void aTablesLinesGoOverAnother() {
        JdkTable t = JdkTable.E2026_12_TABLE.with("test", "java.util.HashMap sync");
        assertTrue(t.callSynchronises("java.util.HashMap"));
        assertFalse(JdkTable.E2026_12_TABLE.callSynchronises("java.util.HashMap"));
        assertFalse(t.callSynchronises("java.util.HashSet"));
    }
}

package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import javax.tools.ToolProvider;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code Gatherers.mapConcurrent} (JDK 24), which starts a virtual thread for each element, and waits for it, in a class of
 * the JDK's that isn't stepped inside: the threads are the run's. The program is compiled here, as this module's tests are
 * for JDK 21.
 */
@Tag("reproducer")
@EnabledIf("onJdk25")
class GatherersTest {
    static boolean onJdk25() {
        return Runtime.version().feature() >= 25;
    }

    private static final String PROGRAM = """
            import java.util.stream.*;
            public class Mapped {
                static int n;
                public static String inOrder() {
                    return Stream.of(1, 2, 3).gather(Gatherers.mapConcurrent(2, x -> x * 2)).toList().toString();
                }
                public static String race() {
                    n = 0;
                    Stream.of(1, 2).gather(Gatherers.mapConcurrent(2, x -> { int v = n; n = v + 1; return x; })).toList();
                    return "" + n;
                }
                public static String oneThrows() {
                    try {
                        return Stream.of(1, 2, 3).gather(Gatherers.mapConcurrent(2, x -> {
                            if (x == 2) { throw new IllegalStateException("two"); }
                            return x;
                        })).toList().toString();
                    } catch (IllegalStateException e) {
                        return e.getMessage();
                    }
                }
                public static String cutShort() {
                    return Stream.of(1, 2, 3).gather(Gatherers.mapConcurrent(3, x -> x)).findFirst().toString();
                }
            }
            """;

    @TempDir
    static Path dir;

    private static Class<?> mapped;

    @BeforeAll
    static void compiled() throws Exception {
        Path source = Files.writeString(dir.resolve("Mapped.java"), PROGRAM);
        int exit = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", dir.toString(), source.toString());
        assertEquals(0, exit);
        mapped = new URLClassLoader(new URL[] {dir.toUri().toURL()}).loadClass("Mapped");
    }

    @Test
    void theResultsAreInOrder() {
        assertEquals(Set.of("[2, 4, 6]"), outcomes("inOrder"));
    }

    @Test
    void theFunctionRunsOnTwoThreadsAtOnce() {
        assertEquals(Set.of("1", "2"), outcomes("race"));
    }

    @Test
    void aFunctionThatThrowsEndsTheStream() {
        assertEquals(Set.of("two"), outcomes("oneThrows"));
    }

    @Test
    void aStreamCutShortCancelsTheRest() {
        assertEquals(Set.of("Optional[1]"), outcomes("cutShort"));
    }

    private static Set<String> outcomes(String program) {
        SearchResult found = Scenario.of(mapped, program).search().bound(1).run();
        return new TreeSet<>(found.outcomes().keySet().stream().map(String::strip).toList());
    }
}

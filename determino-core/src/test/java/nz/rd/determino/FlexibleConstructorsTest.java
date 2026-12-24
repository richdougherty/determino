package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.StringWriter;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Statements before {@code super(..)} (JEP 513, JDK 25): a constructor reads another object's fields and writes its own
 * there. The program is compiled here, as this module's tests are for JDK 21. See also {@link BeforeSuperTest}.
 */
@Tag("reproducer")
@EnabledIf("onJdk25")
class FlexibleConstructorsTest {
    static boolean onJdk25() {
        return Runtime.version().feature() >= 25;
    }

    private static final String PROGRAM = """
            public final class Flexible {
                static class Box { int x, y; }

                static Base shared;

                static class Base {
                    final int seenBySuper;
                    Base(boolean publish) {
                        seenBySuper = own();
                        if (publish) { shared = this; }
                    }
                    int own() { return -1; }
                }

                static class Sub extends Base {
                    int own;
                    final int sum;
                    Sub(Box box, boolean publish) {
                        box.y = 5;
                        int x = box.x;
                        own = x + 1;
                        sum = box.y;
                        super(publish);
                    }
                    @Override int own() { return own; }
                }

                /** One thread: super's constructor and later code see what was written before it. */
                public static String own() {
                    Box box = new Box();
                    box.x = 1;
                    Sub s = new Sub(box, false);
                    return s.seenBySuper + " " + s.own + " " + s.sum + " " + box.y;
                }

                /** Another thread writes x, and then reads y: the constructor writes y, and then reads x. */
                public static String box() throws InterruptedException {
                    Box box = new Box();
                    int[] saw = new int[2];
                    Thread a = new Thread(() -> saw[0] = new Sub(box, false).own - 1);
                    Thread b = new Thread(() -> { box.x = 1; saw[1] = box.y; });
                    a.start(); b.start(); a.join(); b.join();
                    return saw[0] + " " + saw[1];
                }

                /** Super's constructor publishes the object, by a race: what does a thread that finds it read in own? */
                public static String published() throws InterruptedException {
                    shared = null;
                    Box box = new Box();
                    String[] saw = new String[1];
                    Thread a = new Thread(() -> new Sub(box, true));
                    Thread b = new Thread(() -> { Base s = shared; saw[0] = s == null ? "none" : "" + s.own(); });
                    a.start(); b.start(); a.join(); b.join();
                    return saw[0];
                }

                static class Late extends Base {
                    int own;
                    Late(Box box) {
                        super(false);
                        own = box.x + 1;
                        shared = this;
                    }
                    @Override int own() { return own; }
                }

                /** The same with the field written, and the object published, after super. */
                public static String publishedAfter() throws InterruptedException {
                    shared = null;
                    Box box = new Box();
                    String[] saw = new String[1];
                    Thread a = new Thread(() -> new Late(box));
                    Thread b = new Thread(() -> { Base s = shared; saw[0] = s == null ? "none" : "" + s.own(); });
                    a.start(); b.start(); a.join(); b.join();
                    return saw[0];
                }
            }
            """;

    @TempDir
    static Path dir;

    private static ClassLoader program;

    @BeforeAll
    static void compile() throws Exception {
        Path source = Files.writeString(dir.resolve("Flexible.java"), PROGRAM);
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        StringWriter said = new StringWriter();
        try (var files = javac.getStandardFileManager(null, null, null)) {
            var task = javac.getTask(said, files, null, List.of("-d", dir.toString()), null, files.getJavaFileObjects(source));
            assertEquals(true, task.call(), said::toString);
        }
        program = new URLClassLoader(new URL[] {dir.toUri().toURL()}, FlexibleConstructorsTest.class.getClassLoader());
    }

    private static Scenario scenario(String name, MemoryModel model) {
        return Scenario.of(program, "Flexible", name).memoryModel(model);
    }

    private static Set<String> outcomes(Scenario s) {
        return new TreeSet<>(s.explore(2, Reduction.NEEDED_DEPARTURES, 5_000).outcomes().keySet());
    }

    @ParameterizedTest
    @EnumSource(MemoryModel.class)
    void whatIsWrittenBeforeSuperIsThere(MemoryModel model) {
        Scenario s = scenario("own", model);
        assertEquals("2 2 5 5", s.run(Oracle.usual()).label());
        assertEquals("2 2 5 5", s.run(new Script()).label());
        assertEquals(Set.of("2 2 5 5"), outcomes(s));
    }

    @Test
    void anotherObjectsFieldsAreSharedOnes() {
        assertEquals(Set.of("0 5", "1 0", "1 5"), outcomes(scenario("box", MemoryModel.SEQUENTIAL)));
        for (MemoryModel weak : List.of(MemoryModel.X86_64, MemoryModel.ARM64, MemoryModel.JMM)) {
            assertEquals(Set.of("0 0", "0 5", "1 0", "1 5"), outcomes(scenario("box", weak)), weak.name());
        }
    }

    /**
     * Pins a gap, in docs/internals.md ("Where the models are stricter than the real thing"): a thread that finds the object by a race may read own's 0
     * under ARM64 and JMM, if the store that publishes it is seen first. The write before {@code super(..)} is the
     * JVM's own, as no code but the constructor's may hold the object yet, so no search shows that.
     */
    @Test
    void aFieldWrittenBeforeSuperIsNeverSeenAsZero() {
        for (MemoryModel m : MemoryModel.values()) {
            assertEquals(Set.of("1", "none"), outcomes(scenario("published", m)), m.name());
        }
        for (MemoryModel weak : List.of(MemoryModel.ARM64, MemoryModel.JMM)) { // The same write after super(..).
            assertEquals(Set.of("0", "1", "none"), outcomes(scenario("publishedAfter", weak)), weak.name());
        }
    }
}

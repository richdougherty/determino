package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.EverydayReading;
import examples.jdk.EverydaySharing;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Stream;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * What programs do with the JDK every day: a search of two threads that share its objects finds all it should, and says
 * nothing of a program that does nothing wrong. A new idiom to cover is one more method in the example classes.
 */
class EverydayCodeTest {
    /** The classes that block, which a run has inside only when asked. */
    private static final Set<String> BLOCK = Set.of("sem", "phaser", "latch", "future", "futureChain", "task");

    static Stream<String> sharing() {
        return methods(EverydaySharing.class);
    }

    static Stream<String> reading() {
        return methods(EverydayReading.class);
    }

    private static Stream<String> methods(Class<?> c) {
        return Arrays.stream(c.getDeclaredMethods())
                .filter(m -> Modifier.isPublic(m.getModifiers()))
                .map(Method::getName)
                .sorted();
    }

    /**
     * Was: a change to {@code Collections.newSetFromMap(new ConcurrentHashMap<>())} was no step, so no thread came between
     * two; and {@code Collections.asLifoQueue} of a concurrent deque was reported as used by two threads at once.
     */
    @ParameterizedTest
    @MethodSource("sharing")
    @Tag("reproducer")
    void aLookComesBeforeBetweenAndAfterTwoChanges(String method) {
        Scenario s = Scenario.of(EverydaySharing.class, method).edition(Edition.E2026_12_TYPICAL);
        if (BLOCK.contains(method)) {
            s = s.treat(Treatment.UNDER_TEST, "java.util.concurrent.**");
        }
        SearchResult r = s.memoryModel(MemoryModel.SEQUENTIAL).search().bound(2).run();
        assertEquals(Set.of("0", "1", "2"), r.outcomes().keySet());
        assertTrue(r.complete());
    }

    @ParameterizedTest
    @MethodSource("reading")
    @Tag("reproducer")
    void readingTogetherIsNeverReported(String method) {
        SearchResult r = Scenario.of(EverydayReading.class, method)
                .edition(Edition.E2026_12_TYPICAL).search().bound(1).maxRuns(300).run();
        assertEquals(Set.of("same"), r.outcomes().keySet());
    }
}

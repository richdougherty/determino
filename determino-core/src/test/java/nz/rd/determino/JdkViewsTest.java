package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.JdkViews;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What a thread wrote, the JDK's code finds when it reads it, and the other way round: no store of the thread's own still
 * waits in its buffer (X86_64), and no model gives an older value (the JMM's read hoisted out of a loop). Each program has one thread, so the JVM's answer is the only one.
 */
class JdkViewsTest {
    @ParameterizedTest
    @Tag("reproducer")
    @ValueSource(
            strings = {
                "modCount",
                "inheritedFields",
                "pushedBack",
                "overwritten",
                "serialized",
                "serializedByItsMethod",
                "writtenWhileSerialized",
                "fieldWrittenWhileSerialized",
                "handles",
                "records",
                "copied",
                "whileGoneOver",
                "comparing",
                "byAField",
                "thrown",
                "filledThenThrown",
                "filledThenThrownOneMadeBefore",
                "filledThenThrownWithALock",
                "filledThenAMethodThrew",
                "filledThenFailed",
                "readRoundAFill",
                "readRoundASet",
                "readByACallback",
                "readRoundAnAdd",
                "cloned"
            })
    void theJdksCodeReadsWhatTheThreadWrote(String program) throws Exception {
        String jvm = (String) JdkViews.class.getMethod(program).invoke(null);
        for (MemoryModel model : MemoryModel.values()) {
            SearchResult r = Scenario.of(JdkViews.class, program)
                    .memoryModel(model)
                    .explore(2, Reduction.NEEDED_DEPARTURES);
            assertEquals(Set.of(jvm), r.outcomes().keySet(), model::toString);
        }
    }

    /** The handler for what a method wrote before it threw, inside the run's collector's own around the method. */
    @Test
    @Tag("reproducer")
    void aMethodThatThrowsRunsWithThePreciseCollector() {
        assertEquals(
                "ab",
                Scenario.of(JdkViews.class, "filledThenThrownOneMadeBefore")
                        .preciseGc()
                        .run(Oracle.usual())
                        .label());
    }

    /** The other thread's write may come before a read through a view of the array, between the two reads, or after. */
    @ParameterizedTest
    @ValueSource(strings = {"readThroughAView", "readThroughAnIterator", "readThroughABuffer"})
    void aReadThroughAViewIsAStep(String program) {
        for (MemoryModel model : MemoryModel.values()) {
            Set<String> found = outcomes(program, model);
            assertTrue(found.containsAll(Set.of("0 0", "0 1", "1 1")), model + " " + found);
        }
    }

    /**
     * Pins today's behaviour, an accepted gap (missing, not wrong): a call that is given an object lets all the thread's
     * stores go, fields too, so "0 0", which a machine shows, isn't found.
     */
    @Test
    void aCallGivenAnObjectLetsAllStoresGo() {
        assertEquals(Set.of("0 1", "1 0", "1 1"), outcomes("storeThenAddThenLoad", MemoryModel.X86_64));
    }

    private static Set<String> outcomes(String program, MemoryModel model) {
        return Scenario.of(JdkViews.class, program)
                .memoryModel(model)
                .explore(3, Reduction.NEEDED_DEPARTURES)
                .outcomes()
                .keySet();
    }

    /** A run has the JDK's collections as views of its own, which no stream could write: a marshaller of Apache Ignite's. */
    @Test
    @Tag("reproducer")
    void theJdksCollectionsAreWrittenToAStream() throws Exception {
        assertEquals("true all read back", examples.jdk.WrittenViews.written());
        assertEquals(
                "true all read back",
                Scenario.of(examples.jdk.WrittenViews.class, "written")
                        .run(Oracle.usual())
                        .label());
    }

    /** {@code Throwable}'s list of suppressed exceptions is the JDK's, where a stream named the run's copy of its class. */
    @Test
    @Tag("reproducer")
    void anExceptionIsReadFromAStream() throws Exception {
        String jvm = examples.jdk.WrittenViews.exceptions();
        assertEquals("plain 0, thrown cause first second 7", jvm);
        assertEquals(
                jvm,
                Scenario.of(examples.jdk.WrittenViews.class, "exceptions")
                        .run(Oracle.usual())
                        .label());
    }
}

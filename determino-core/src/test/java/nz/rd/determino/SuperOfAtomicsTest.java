package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.SuperOfAtomics;
import java.util.Set;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@code super.set(..)}, {@code super.get()} in a program's subclass of one of the JDK's atomics (or of another class of the
 * JDK's that threads meet in and that the run has no copy of): the same operation as {@code set(..)}, with its step and its
 * order. They were made as they are, unseen: a value handed over by one was missing what was written before it. And a
 * subclass's own {@code intValue()} is what runs, under a memory model too.
 */
@Tag("reproducer")
class SuperOfAtomicsTest {
    private static SearchResult search(String program, MemoryModel model) {
        return Scenario.of(SuperOfAtomics.class, program)
                .memoryModel(model)
                .search()
                .bound(2)
                .maxRuns(2000)
                .run();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "ref", "refSwapped", "deeperRef", "integer", "intValue", "intValueByTheJdksType", "longInteger", "bool", "array", "adder", "stampedLock",
                "longs", "refs", "stamp", "mark", "doubles", "maxLong", "maxDouble", "referred"
            })
    void aValueHandedOverBySuperBringsWhatWasWrittenBeforeIt(String program) {
        for (MemoryModel model : new MemoryModel[] {MemoryModel.X86_64, MemoryModel.ARM64, MemoryModel.JMM}) {
            assertEquals(
                    Set.of("none", "found 1"),
                    search(program, model).outcomes().keySet(),
                    program + " under " + model);
        }
    }

    /**
     * The JDK's code reads an atomic by its {@code get}, unseen: on ARM64 its text could say that it is set to a thread that
     * then missed what was written before.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "text", "concatenated", "formatted", "inAList", "arraysText", "byteValue", "subclassesText", "asANumber"
            })
    void anAtomicsTextBringsWhatWasWrittenBeforeItWasSet(String program) {
        for (MemoryModel model : MemoryModel.values()) {
            if (model != MemoryModel.SEQUENTIAL) {
                assertEquals(
                        Set.of("none", "found 1"),
                        search(program, model).outcomes().keySet(),
                        program + " under " + model);
            }
        }
    }

    /** The look at the text is a volatile read, so it comes after the thread's own volatile write, and what follows after it. */
    @ParameterizedTest
    @ValueSource(strings = {"eachSetsOne", "setAndAdd", "setLookRead"})
    void aLookAtAnAtomicsTextComesAfterTheThreadsOwnVolatileWrite(String program) {
        for (MemoryModel model : new MemoryModel[] {MemoryModel.X86_64, MemoryModel.ARM64}) {
            assertTrue(!search(program, model).outcomes().containsKey("0 0"), program + " under " + model);
        }
    }

    /** The check of a list's use saw no order between the two threads, and said {@code CONCURRENT_USE}. */
    @ParameterizedTest
    @ValueSource(strings = {"listByText", "listByConcatenation", "listByArraysText", "listBySuper"})
    void aListHandedOverByAnAtomicIsUsedByOneThreadAtATime(String program) {
        for (MemoryModel model : new MemoryModel[] {MemoryModel.SEQUENTIAL, MemoryModel.X86_64, MemoryModel.ARM64}) {
            assertEquals(
                    Set.of("none", "size 1"),
                    search(program, model).outcomes().keySet(),
                    program + " under " + model);
        }
    }

    @Test
    void aThreadSeesItsOwnStoreInAnAtomicsText() {
        for (MemoryModel model : MemoryModel.values()) {
            assertEquals(Set.of("1 2"), search("ownStore", model).outcomes().keySet(), "under " + model);
        }
    }

    @Test
    void aCallOfSuperIsAPlaceToSwitchThreads() {
        assertTrue(search("lost", MemoryModel.SEQUENTIAL).outcomes().containsKey("1"));
    }

    @Test
    void anOverrideRunsThroughTheJdksTypesToo() throws Exception {
        assertEquals("40 40 4", SuperOfAtomics.overridden());
        assertEquals(
                Set.of("40 40 4"),
                search("overridden", MemoryModel.SEQUENTIAL).outcomes().keySet());
    }
}

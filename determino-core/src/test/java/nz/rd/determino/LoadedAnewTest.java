package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.memory.LoadedAnew;
import java.util.Set;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A read may keep the value it had before ({@code hoistedReads}), as a compiler that has moved it out of a loop, but not when the
 * reference it reads through has been loaded anew.
 */
@Tag("reproducer")
class LoadedAnewTest {
    @ParameterizedTest
    @CsvSource({"field,SEQUENTIAL", "field,X86_64", "field,ARM64", "element,SEQUENTIAL", "element,X86_64", "element,ARM64",
        "atomicReference,SEQUENTIAL", "atomicReference,X86_64", "atomicReference,ARM64",
        "atomicReferenceArray,SEQUENTIAL", "atomicReferenceArray,X86_64", "atomicReferenceArray,ARM64"})
    void whatIsReadThroughANewlyLoadedReferenceIsReadAgain(String program, MemoryModel model) {
        SearchResult r = Scenario.of(LoadedAnew.class, program).memoryModel(model).explore(3);
        assertEquals(Set.of("0 -1", "0 1", "1 -1", "1 1"), r.outcomes().keySet(), r.toString());
    }

    @ParameterizedTest
    @CsvSource({"loop,SEQUENTIAL", "loop,X86_64", "loopThroughAnElement,SEQUENTIAL", "loopThroughAnElement,X86_64"})
    void aLoopsReadsMayBothBeMadeOnce(String program, MemoryModel model) {
        SearchResult r = Scenario.of(LoadedAnew.class, program).memoryModel(model).explore(3);
        assertTrue(r.outcomes().containsKey("0 1 then 0 1"), r.toString());
        SearchResult without = Scenario.of(LoadedAnew.class, program).memoryModel(MemoryModel.SEQUENTIAL).hoistedReads(false).explore(3);
        assertTrue(!without.outcomes().containsKey("0 1 then 0 1"), without.toString());
    }
}

package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.litmus.ReassignedParameter;
import java.util.Set;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** What a method reads through or locks may still be its parameter, though it assigns another object to it on some path. */
@Tag("reproducer")
class ReassignedParameterTest {
    @ParameterizedTest
    @EnumSource(value = MemoryModel.class, names = {"ARM64", "ARM32", "POWER"})
    void aReadThroughItIsAfterTheLoadThatGaveIt(MemoryModel model) {
        SearchResult r = search("readAgain", model, 2);
        assertEquals(Set.of("0 -1", "0 1", "1 -1", "1 1"), r.outcomes().keySet(), r.toString());
    }

    @ParameterizedTest
    @EnumSource(value = MemoryModel.class, names = {"X86_64", "ARM64"})
    void aLockOnItIsNotLeftOut(MemoryModel model) {
        SearchResult r = search("sharedLock", model, 2);
        assertEquals(Set.of("2"), r.outcomes().keySet(), r.toString());
    }

    private static SearchResult search(String program, MemoryModel model, int bound) {
        return Scenario.of(ReassignedParameter.class, program).memoryModel(model).explore(bound);
    }
}

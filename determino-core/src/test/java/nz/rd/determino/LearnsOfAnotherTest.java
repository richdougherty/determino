package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.threads.LearnsOfAnother;
import java.util.Set;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What a thread learns of another without waiting for it (that it has ended, that it interrupted this one, that it sent
 * something) orders this thread's later loads after what the other did first, under every model. The model and the
 * concurrent-use check had the order, but by default ({@code LOAD_SCHEDULING}, under X86_64) the compiler's place for the
 * load could be before it: 0, which no JVM gives. {@code getState()} had no order at all.
 */
class LearnsOfAnotherTest {
    @ParameterizedTest
    @ValueSource(strings = {"isAlive", "join", "getState", "getThreadGroup", "isInterrupted", "interrupted", "pipe", "accept", "socket", "datagram", "text"})
    @Tag("reproducer")
    void whatAThreadDidBeforeAnotherLearnsOfItIsSeen(String by) {
        for (MemoryModel model : MemoryModel.values()) {
            SearchResult r = Scenario.of(LearnsOfAnother.class, "run", by).memoryModel(model).search().bound(2).maxRuns(20_000).run();
            assertTrue(r.complete(), r.summary());
            assertEquals(Set.of("1", "early"), r.outcomes().keySet(), by + " under " + model);
        }
    }

    /** Nor is a register copy from before it learned: the compiler keeps none across a volatile read or an unseen call. */
    @ParameterizedTest
    @ValueSource(strings = {"isAlive", "getState", "isInterrupted"})
    @Tag("reproducer")
    void norIsACopyFromBeforeKept(String by) {
        for (MemoryModel model : MemoryModel.values()) {
            SearchResult r = Scenario.of(LearnsOfAnother.class, "again", by)
                    .edition(Edition.E2026_12_MAXIMAL)
                    .memoryModel(model)
                    .search()
                    .bound(2)
                    .maxRuns(20_000)
                    .run();
            assertTrue(r.complete(), r.summary());
            assertEquals(Set.of("0 then 1", "1 then 1", "early"), r.outcomes().keySet(), by + " under " + model);
        }
    }
}

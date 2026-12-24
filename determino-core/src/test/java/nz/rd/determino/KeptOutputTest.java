package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.PrintStreamKept;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** {@code System.out} kept by one thread and written by others. */
@Tag("reproducer")
class KeptOutputTest {
    /**
     * Was: "no step for 6 seconds or more", the run ended. {@code System.out} was a stream of the thread that read
     * it, whose real lock that thread held where its line was a step; the other thread waited on it for real. With
     * {@code print}, the two threads' text was one line.
     */
    @ParameterizedTest
    @ValueSource(strings = {"println", "format", "printf", "print"})
    void twoThreadsPrintThroughAStreamKeptInAField(String how) {
        SearchResult r = Scenario.of(PrintStreamKept.class, "twoThreads", how)
                .memoryModel(MemoryModel.SEQUENTIAL)
                .search()
                .bound(2)
                .run();
        assertEquals(Set.of("a b", "b a"), r.outcomes().keySet());
    }

    /** Was: false, one to a thread, so {@code synchronized (System.out)} kept no other thread out. */
    @Test
    void everyThreadsSystemOutIsOneStream() {
        assertEquals("true", Scenario.of(PrintStreamKept.class, "oneStream").run(Oracle.usual()).label());
    }
}

package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.threads.HashesInThreads;
import java.util.Set;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Test;

/** An identity hash code doesn't hang on what a search isn't told. */
class HashesInSearchTest {
    private static Set<String> outcomes(String method, Reduction reduction) {
        return Scenario.of(HashesInThreads.class, method)
                .memoryModel(MemoryModel.SEQUENTIAL)
                .explore(1, reduction)
                .outcomes()
                .keySet();
    }

    /**
     * It was made from the object's name, and the count in that from which thread had come to the lock first, before its
     * step: there were two hashes, of which a search that leaves out runs found one.
     */
    @Test
    void aThreadsNewObjectHasOneHashWhoeverUsedTheLockFirst() {
        Set<String> all = outcomes("afterALock", Reduction.NONE);
        assertEquals(1, all.size(), all.toString());
        assertEquals(all, outcomes("afterALock", Reduction.NEEDED_DEPARTURES));
    }

    /** Which of two threads asks first may show in the hash, and both ways are found. The two get the same one. */
    @Test
    void anObjectsHashIsOneForBothThreads() {
        Set<String> all = outcomes("ofOneObject", Reduction.NONE);
        assertEquals(all, outcomes("ofOneObject", Reduction.NEEDED_DEPARTURES));
        assertEquals(0, all.stream().filter(o -> o.contains("and")).count(), all.toString());
    }
}

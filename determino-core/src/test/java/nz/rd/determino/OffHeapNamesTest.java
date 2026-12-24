package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import nz.rd.determino.run.Search;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

/**
 * Memory outside the heap is where the host's allocator puts it, elsewhere in each run. A search compares the steps of one
 * run with another's, so a place named by its address looked like two, and runs that race there were left out: the
 * search lost outcomes and said that it was complete.
 */
class OffHeapNamesTest {
    private static final Unsafe UNSAFE = unsafe();

    private static Unsafe unsafe() {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (Unsafe) f.get(null);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** The search, with the block that each run gave back taken before the next run: that one's is somewhere else. */
    private static SearchResult search(Class<?> c, String method, int bound, MemoryModel model) {
        List<Long> taken = new ArrayList<>();
        try {
            Search s = Scenario.of(c, method).memoryModel(model).search().onProgress(Duration.ofNanos(1), p -> {
                for (int size : new int[] {8, 24, 64}) {
                    taken.add(UNSAFE.allocateMemory(size));
                }
            });
            SearchResult r = (bound < 0 ? s : s.bound(bound)).run();
            assertTrue(r.complete(), r.stopped());
            return r;
        } finally {
            taken.forEach(UNSAFE::freeMemory);
        }
    }

    private static void finds(Class<?> c, String method, String... outcomes) {
        for (int bound : new int[] {1, 2, -1}) {
            assertEquals(
                    Set.of(outcomes),
                    search(c, method, bound, MemoryModel.SEQUENTIAL).outcomes().keySet(),
                    method + (bound < 0 ? " without a bound" : " with bound " + bound));
        }
    }

    @Test
    @Tag("reproducer")
    void aSearchFindsARaceOnMemoryThatMovesFromRunToRun() {
        finds(examples.memory.OffHeap.class, "lostUpdate", "1", "2");
    }

    @Test
    @Tag("reproducer")
    void aSearchFindsARaceInADirectBufferThatMovesFromRunToRun() {
        finds(examples.memory.OffHeap.class, "direct", "1", "2");
    }

    @Test
    void aSearchFindsARaceInAMappedFile() {
        finds(examples.memory.OffHeap.class, "mapped", "1", "2");
    }

    @Test
    @Tag("reproducer")
    void aSearchFindsARaceBesideMemoryThatIsNotShared() {
        finds(examples.memory.OffHeap.class, "ownThenShared", "1 1 1", "2 1 1");
    }

    @Test
    @Tag("reproducer")
    void aSearchFindsARaceBetweenAddresses() {
        finds(examples.atomic.Filled.class, "address", "0 then 1", "1 then 1");
    }

    /** What a report or a schedule says of such a place is the same each time, too. */
    @Test
    @Tag("reproducer")
    void noRunNamesAnAddressOfTheHosts() {
        SearchResult r = search(examples.memory.OffHeap.class, "lostUpdate", 1, MemoryModel.SEQUENTIAL);
        String said = r.races() + " " + r.schedules();
        assertTrue(said.contains("memory@"), said);
        assertFalse(said.matches("(?s).*memory( word)?@[0-9a-f]{6}.*"), said);
    }

    /** Where the allocator gives a freed block again, a stale read doesn't return what was written there before. */
    @Test
    void aBlockAllocatedWhereAnotherWasHoldsNoneOfItsWrites() {
        for (MemoryModel model : MemoryModel.values()) {
            for (String method : new String[] {"again", "directAgain"}) {
                assertEquals(
                        Set.of("0", "5"),
                        Scenario.of(examples.memory.OffHeap.class, method).memoryModel(model).search().bound(1).run().outcomes().keySet(),
                        method + " under " + model);
            }
        }
    }

    /** The end of a block made larger held what the host's memory had last. */
    @Test
    @Tag("reproducer")
    void aBlockMadeLargerHoldsWhatItHeldAndZeros() throws Exception {
        for (int i = 0; i < 50; i++) { // Memory with something in it, for the host to give out.
            long a = UNSAFE.allocateMemory(4096);
            UNSAFE.setMemory(a, 4096, (byte) -1);
            UNSAFE.freeMemory(a);
        }
        assertEquals("7 then 0", Scenario.of(examples.memory.OffHeap.class, "grown").run(nz.rd.determino.run.Oracle.usual()).label());
    }
}

package examples.junit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import nz.rd.determino.junit.DeterminoTest;

/** docs/start.md: a test of code on a thread pool, which waits for the pool before it asserts. */
class PoolCounterTest {
    // doc:begin pool
    @DeterminoTest
    void everyVisitIsCounted() {
        AtomicInteger visits = new AtomicInteger();
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            pool.submit(visits::incrementAndGet);
            pool.submit(visits::incrementAndGet);
        } // close() waits for both
        assertEquals(2, visits.get());
    }
    // doc:end pool
}

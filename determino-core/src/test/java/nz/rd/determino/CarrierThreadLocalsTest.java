package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Test;

/**
 * The host threads that carry a run's threads are reused by later runs (the engine's {@code Carrier}). A thread-local
 * is kept in the host thread, so without care a run would find what an earlier run left: in the thread-locals of
 * classes outside the sandbox (the JDK's own, this one), which every run shares.
 */
public class CarrierThreadLocalsTest {
    /** A thread-local of a class outside the sandbox: the same object in every run. */
    public static final ThreadLocal<String> OUTSIDE = new ThreadLocal<>();

    @Test
    void aRunDoesNotSeeAThreadLocalAnEarlierRunLeftOnItsCarrier() {
        Scenario s = Scenario.main(examples.threads.LeavesAThreadLocal.class)
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(MemoryModel.SEQUENTIAL);
        for (int run = 0; run < 5; run++) {
            assertEquals("main null thread null", s.run(Oracle.usual()).label(), "run " + run);
        }
    }
}

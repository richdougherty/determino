package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import examples.juc.InterruptHunt;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The JDK's blocking primitives under interrupts from outside, used correctly (retrying what was interrupted), keep
 * every invariant; skipping an interrupted operation loses items.
 */
class InterruptHuntTest {
    private static Scenario interrupted(String which) {
        return Scenario.of(InterruptHunt.class, "scenario", which).memoryModel(MemoryModel.JMM).treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).interrupts("!main");
    }

    @ParameterizedTest(name = "{0} keeps its promises when interrupted")
    @ValueSource(strings = {"LinkedBlockingQueue", "LinkedBlockingDeque", "ArrayBlockingQueue", "SynchronousQueue",
            "LinkedTransferQueue", "PriorityBlockingQueue", "Semaphore", "CountDownLatch", "ThreadPoolExecutor", "FutureTask",
            "CancelLeak", "ShutdownNow"})
    void primitivesKeepTheirPromises(String which) {
        Scenario s = interrupted(which);
        // LibRuns skips PRUNED runs (a promise load buffering made and no thread kept): no outcome of the program.
        assertEquals(Set.of("ok"), LibRuns.outcomes(s, 20), which);
    }

    @Test
    void skippingInterruptedOperationsLosesItems() {
        Scenario s = interrupted("LinkedBlockingQueue_NO_RETRY");
        for (int seed = 0; seed < 100; seed++) {
            Outcome o = s.run(Oracle.random(seed, 0.3));
            if (!o.label().equals("ok")) {
                assertEquals(o.label(), s.replay(o.schedule()).label(), "its schedule replays");
                return;
            }
        }
        fail("an interrupted, skipped operation never lost anything");
    }
}

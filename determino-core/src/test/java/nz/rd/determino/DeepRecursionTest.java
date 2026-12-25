package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.threads.DeepRecursion;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Programs that recurse some thousands deep, or deeper on a thread made for it, have the JVM's answer; endless ones overflow. */
class DeepRecursionTest {
    private static Outcome run(String method, Object... args) {
        return Scenario.of(DeepRecursion.class, method, args).stepLimit(1_000_000).run(Oracle.random(1, 0.1));
    }

    @Test
    void theMainThreadAndAnotherGoSomeThousandsDeep() {
        assertEquals("5000 5000", run("onTwoThreads", 5_000).label());
    }

    @Test
    void soDoesARecursionThatTakesSteps() {
        assertEquals("10000", run("withAField", 5_000).label());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aThreadHasTheLargerStackItWasMadeWith(boolean built) {
        assertEquals("1000000", run("onAThreadWithAStackOfItsOwn", built, 1_000_000).label());
    }

    @Test
    void anOverflowIsStillTheProgramsToCatch() {
        assertEquals("caught caught", run("overflows", 2).label());
    }

    /** With a larger stack it took all the steps that a run may take first, the more so once the JVM had compiled it. */
    @Test
    @Tag("reproducer")
    void anOverflowComesLongBeforeTheStepLimit() {
        for (int i = 0; i < 10; i++) {
            Outcome o = Scenario.of(DeepRecursion.class, "overflowsWithSteps", 0)
                    .memoryModel(MemoryModel.X86_64)
                    .run(Oracle.usual());
            assertEquals("caught", o.label());
            assertTrue(o.steps() < 500_000, o.steps() + " steps in run " + i);
        }
    }

    /**
     * The handler that leaves a monitor is tried again when it throws, and it threw for want of stack, at the same depth each
     * time: the run stood still and was given up.
     */
    @ParameterizedTest
    @ValueSource(strings = {"block", "method", "beside"})
    void anOverflowLeavesTheMonitorsItWasIn(String how) {
        for (MemoryModel model : new MemoryModel[] {MemoryModel.SEQUENTIAL, MemoryModel.X86_64}) {
            assertEquals(
                    "caught -1",
                    Scenario.of(DeepRecursion.class, "overflowsWithLocks", how)
                            .memoryModel(model)
                            .run(Oracle.usual())
                            .label(),
                    how + " under " + model);
        }
    }
}

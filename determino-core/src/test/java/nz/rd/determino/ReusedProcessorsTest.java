package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.reuse.ProcessorsCaptured;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.internal.sandbox.Program;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A copy's static initialiser that the JVM runs, once per loader, can capture the processor count: the stream's task
 * class sets {@code LEAF_TARGET} from the common pool's parallelism. Its static is final, so the loader is given back.
 * The idle loaders are kept by what such initialisers may capture (the processors, the carriers, the time zone, the
 * locale, the node's properties: {@code Program.takeLoader}), so a scenario with other {@code processors()} sharing the
 * program never takes it. Before, it took it and saw the first scenario's count until a reuse check turned reuse off.
 */
class ReusedProcessorsTest {
    private static final String TWO = "processors=2 parallelism=1 splits=3 sum=2016";
    private static final String EIGHT = "processors=8 parallelism=7 splits=31 sum=2016";
    /** Eight processors, with the leaves sized for two: the stale value. */
    private static final String EIGHT_STALE = "processors=8 parallelism=7 splits=3 sum=2016";

    private boolean reused;

    @BeforeEach
    void reuseOn() {
        reused = Program.reusesClasses();
        Program.reuseClasses(true);
    }

    @AfterEach
    void reuseAsItWas() {
        Program.reuseClasses(reused);
    }

    private static Scenario splits(int processors) {
        return Scenario.of(ProcessorsCaptured.class, "splits").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).processors(processors);
    }

    @Test
    void onItsOwnProgramEachProcessorCountSizesTheLeaves() {
        assertEquals(TWO, splits(2).run(Oracle.usual()).label());
        assertEquals(EIGHT, splits(8).run(Oracle.usual()).label());
    }

    /** A scenario with other processors on the same program takes no loader made under the earlier count. */
    @Test
    void aScenarioWithOtherProcessorsNeverTakesALoaderMadeUnderTheEarlierCount() {
        Scenario two = splits(2);
        for (int i = 0; i < 3; i++) { // New loader, then reused runs 1 and 2.
            assertEquals(TWO, two.run(Oracle.usual()).label());
        }
        Scenario eight = two.processors(8); // The same program.
        // Not the two-processor loader, which would size the leaves for two (EIGHT_STALE). It may be one made for
        // eight by an earlier test in this JVM (the program is shared, and so is its pool), so the label is the check,
        // not whether a loader was made.
        assertEquals(EIGHT, eight.run(Oracle.usual()).label(), "not the two-processor loader");
        long reused = eight.program.loadersReused();
        for (int i = 0; i < 3; i++) { // Its own loader, reused, checked on the 1st, 2nd and 4th reused runs.
            assertEquals(EIGHT, eight.run(Oracle.usual()).label());
        }
        assertTrue(eight.program.loadersReused() > reused, eight.program.loaderCounts());
        assertNull(eight.program.reuseOff());
        assertEquals(TWO, two.run(Oracle.usual()).label(), "the two-processor loaders are still there for it");
        assertNull(two.program.reuseOff());
    }

    /**
     * A checked random run with other processors on the same program finishes as on its own program: the replay on new
     * classes ({@code Program.verifyReuse}) agrees. Before the pool was keyed it took the stale loader, and the check's
     * replay ended {@code DIVERGED}, naming no reuse. A mismatch can still surface as
     * DIVERGED for any other difference a check finds.
     */
    @Test
    void aCheckedRandomRunWithOtherProcessorsFinishesAsOnItsOwnProgram() {
        assertEquals(Outcome.Kind.FINISHED, splits(8).run(Oracle.random(1, 0.3)).kind(), "on its own program");
        Scenario two = splits(2);
        for (int i = 0; i < 3; i++) {
            two.run(Oracle.usual());
        }
        Scenario eight = two.processors(8);
        eight.run(Oracle.usual());
        eight.run(Oracle.usual()); // Its own loader, reused once: the next reused run is checked.
        Outcome o = eight.run(Oracle.random(1, 0.3));
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        assertNull(eight.program.reuseOff());
    }
}

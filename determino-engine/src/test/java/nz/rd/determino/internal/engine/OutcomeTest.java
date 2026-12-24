package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.OptionalInt;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Schedule;
import org.junit.jupiter.api.Test;

/** An outcome's exit status: a field of its own, set where the run ends EXITED, never read back out of the detail. */
class OutcomeTest {
    private static Outcome outcome(Outcome.Kind kind, String detail, OptionalInt status) {
        return Making.it().outcome(kind, detail, List.of(), null, 0, 0, 0, 0, null, null, null, null, null, status);
    }

    /** The whole int the program gave, not its low eight bits: masking is for a process's parent (the CLI's). */
    @Test
    void anExitedOutcomeKeepsTheWholeStatus() {
        for (int status : new int[] {0, 1, 3, 255, 256, 300, -1, Integer.MIN_VALUE}) {
            assertEquals(
                    OptionalInt.of(status),
                    outcome(Outcome.Kind.EXITED, "status " + status, OptionalInt.of(status)).exitStatus());
        }
    }

    /** The detail is words for people: a status is never parsed out of it. */
    @Test
    void theStatusIsNotReadFromTheDetail() {
        assertEquals(OptionalInt.empty(), outcome(Outcome.Kind.EXITED, "status 3", null).exitStatus());
        assertEquals(OptionalInt.empty(), outcome(Outcome.Kind.FINISHED, "status 3", null).exitStatus());
    }

    @Test
    void onlyAnExitedOutcomeHasAStatus() {
        assertThrows(
                IllegalArgumentException.class,
                () -> outcome(Outcome.Kind.FINISHED, null, OptionalInt.of(0)));
    }

    /** An outcome remade as one that assumed loops are spins keeps its status. */
    @Test
    void assumingKeepsTheStatus() {
        Outcome o = Making.it().outcome(
                Outcome.Kind.EXITED, "status 7", List.of(), new Schedule(List.of()), 0, 0, 0, 0, null, null, null,
                null, null, OptionalInt.of(7));
        assertEquals(OptionalInt.of(7), o.assuming(List.of("a.B#c[1]")).exitStatus());
    }
}

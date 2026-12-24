package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.CallerClass;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Test;

/** {@code StackWalker.getCallerClass()} answers as on the host, past the sandbox's frames. */
class CallerClassTest {
    @Test
    void theCallerIsTheSameAsOnTheHost() {
        String host = CallerClass.scenario();
        assertEquals("B B CallerClass UnsupportedOperationException", host);
        assertEquals(host, Scenario.of(CallerClass.class, "scenario").run(Oracle.usual()).label());
    }
}

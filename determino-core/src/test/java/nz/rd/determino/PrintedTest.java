package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.output.Printed;
import java.util.List;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** A run's output has what the program printed, however the run ended, and a stack trace goes to the program's System.err. */
class PrintedTest {
    private static Outcome run(String method) {
        return Scenario.of(Printed.class, method).stepLimit(2_000).run(Oracle.usual());
    }

    @Test
    @Tag("reproducer")
    void aLineLeftUnendedBeforeAnExceptionIsShown() {
        Outcome o = run("beforeAnException");
        assertEquals(Outcome.Kind.THREW, o.kind());
        assertEquals(List.of("half a line"), o.output());
    }

    @Test
    @Tag("reproducer")
    void linesLeftUnendedInADeadlockAreShownInTheThreadsOrder() {
        Outcome o = run("beforeADeadlock");
        assertEquals(Outcome.Kind.DEADLOCK, o.kind());
        assertEquals(List.of("main waits", "other waits"), o.output());
    }

    @Test
    @Tag("reproducer")
    void aLineLeftUnendedAtTheStepLimitIsShown() {
        Outcome o = run("beforeALoop");
        assertEquals(Outcome.Kind.STEP_LIMIT, o.kind());
        assertEquals(List.of("looping"), o.output());
    }

    @Test
    @Tag("reproducer")
    void aStackTraceGoesToTheSystemErrTheProgramSet() {
        assertEquals("java.lang.IllegalStateException: plain; nothing; its own to a stream", Printed.traces());
        assertEquals(
                List.of("its own", "java.lang.IllegalStateException: plain; nothing; its own to a stream"),
                run("traces").output());
    }
}

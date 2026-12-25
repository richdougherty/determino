package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.CallerClass;
import examples.jdk.StackWalks;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** {@code StackWalker} answers as on the host, without the sandbox's frames. */
class CallerClassTest {
    @Test
    void theCallerIsTheSameAsOnTheHost() {
        String host = CallerClass.scenario();
        assertEquals("B B CallerClass UnsupportedOperationException", host);
        assertEquals(host, Scenario.of(CallerClass.class, "scenario").run(Oracle.usual()).label());
    }

    @Test
    @Tag("reproducer")
    void aWalkShowsNoFrameOfTheSandboxs() throws Exception {
        assertEquals(StackWalks.onAThread(), Scenario.of(StackWalks.class, "onAThread").run(Oracle.usual()).label());
        assertEquals("StackWalks.fromTheFirst, no caller frame, 1", Scenario.of(StackWalks.class, "fromTheFirst").run(Oracle.usual()).label());
    }
}

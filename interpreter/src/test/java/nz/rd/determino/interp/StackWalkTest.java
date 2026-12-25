package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.Test;

/** StackWalker and the loggers that use it (probe.life.Walks), against the JVM this test runs on. */
class StackWalkTest {
    @Test
    void asOnAJvm() {
        String real = (String) probe.life.Walks.all();
        assertEquals(real, new Referee(Platform.sequential(), PlainTest.SOURCE).run("probe.life.Walks#all", Chooser.FIRST).outcome());
    }
}

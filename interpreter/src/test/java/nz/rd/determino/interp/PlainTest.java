package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import nz.rd.determino.interp.classes.ClassSource;
import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.Test;

/** Stage (a): one thread's programs give what the host JVM gives. */
class PlainTest {
    static final ClassSource SOURCE = new ClassSource(Path.of("target/test-classes"));

    static String onHost(String className) throws Exception {
        return String.valueOf(Class.forName(className).getMethod("run").invoke(null));
    }

    @Test
    void aPlainProgramGivesWhatTheHostGives() throws Exception {
        Referee.Run r = new Referee(Platform.sequential(), SOURCE).run("probe.Plain", Chooser.FIRST);
        System.out.println(r.outcome() + "\n" + r.steps() + " steps; models met: " + r.modelsMet());
        assertEquals(onHost("probe.Plain"), r.outcome());
    }
}

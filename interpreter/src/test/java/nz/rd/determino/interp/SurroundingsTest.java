package nz.rd.determino.interp;

import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What a program asks of what is around it comes out as on the JVM that runs this test. */
@DisabledOnOs(value = OS.WINDOWS, disabledReason = "compared with the host, whose files and errors are Windows' there and Linux's in the run; and java.nio.file isn't modelled there")
class SurroundingsTest {
    @ParameterizedTest
    @ValueSource(strings = {"files", "ownClassFile", "domain", "date", "environment", "host", "versionOfAClass", "output", "options", "handlers", "groups", "lambda", "ownFile", "ownDirectory", "setProperties", "seeds", "serializedLambdas", "arrayHandles", "holdsLockOfNull", "checksums"})
    void asOnAJvm(String program) throws Exception {
        String real = String.valueOf(probe.life.Surroundings.class.getMethod(program).invoke(null));
        Referee.Run r = new Referee(Platform.sequential(), PlainTest.SOURCE).run("probe.life.Surroundings#" + program, Chooser.FIRST);
        assertEquals(Ending.RETURNED + " " + real, r.ending() + " " + r.outcome());
    }
}
